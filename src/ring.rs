//! Lock-free single-producer / single-consumer ring buffer of f32 samples.
use std::cell::UnsafeCell;
use std::sync::atomic::{AtomicU64, AtomicUsize, Ordering};
use std::sync::OnceLock;
use std::time::Instant;

/// Microseconds on one clock shared by all audio threads.
pub fn now_us() -> u64 {
    static T0: OnceLock<Instant> = OnceLock::new();
    T0.get_or_init(Instant::now).elapsed().as_micros() as u64
}

pub struct Ring {
    buf: Box<[UnsafeCell<f32>]>,
    mask: usize,
    w: AtomicUsize,
    r: AtomicUsize,
    stamp: AtomicU64, // time of the last push (now_us)
}
unsafe impl Send for Ring {}
unsafe impl Sync for Ring {}

impl Ring {
    pub fn new(min_cap: usize) -> Ring {
        let cap = min_cap.max(2).next_power_of_two();
        let v: Vec<UnsafeCell<f32>> = (0..cap).map(|_| UnsafeCell::new(0.0)).collect();
        Ring { buf: v.into_boxed_slice(), mask: cap - 1, w: AtomicUsize::new(0), r: AtomicUsize::new(0), stamp: AtomicU64::new(0) }
    }
    pub fn cap(&self) -> usize {
        self.mask + 1
    }
    pub fn len(&self) -> usize {
        self.w.load(Ordering::Acquire).wrapping_sub(self.r.load(Ordering::Acquire))
    }
    /// Producer side. Returns how many samples were stored (less than data.len() when the ring is full).
    pub fn push(&self, data: &[f32]) -> usize {
        let w = self.w.load(Ordering::Relaxed);
        let r = self.r.load(Ordering::Acquire);
        let free = self.cap() - w.wrapping_sub(r);
        let n = data.len().min(free);
        for (i, &x) in data[..n].iter().enumerate() {
            unsafe { *self.buf[w.wrapping_add(i) & self.mask].get() = x };
        }
        self.stamp.store(now_us(), Ordering::Relaxed);
        self.w.store(w.wrapping_add(n), Ordering::Release);
        n
    }
    /// When the producer delivered its last block (now_us).
    pub fn stamp(&self) -> u64 {
        self.stamp.load(Ordering::Relaxed)
    }
    /// Consumer side.
    pub fn pop(&self, out: &mut [f32]) -> usize {
        let r = self.r.load(Ordering::Relaxed);
        let w = self.w.load(Ordering::Acquire);
        let n = out.len().min(w.wrapping_sub(r));
        for (i, o) in out[..n].iter_mut().enumerate() {
            *o = unsafe { *self.buf[r.wrapping_add(i) & self.mask].get() };
        }
        self.r.store(r.wrapping_add(n), Ordering::Release);
        n
    }
    /// Consumer side: sample at `offset` from the read position (caller guarantees offset < len()).
    #[inline]
    pub fn peek(&self, offset: usize) -> f32 {
        let r = self.r.load(Ordering::Relaxed);
        unsafe { *self.buf[r.wrapping_add(offset) & self.mask].get() }
    }
    /// Consumer side: drop n samples.
    pub fn skip(&self, n: usize) {
        let r = self.r.load(Ordering::Relaxed);
        let w = self.w.load(Ordering::Acquire);
        let n = n.min(w.wrapping_sub(r));
        self.r.store(r.wrapping_add(n), Ordering::Release);
    }
}

/// Bounded lock-free single-producer / single-consumer queue of arbitrary values (commands to the audio thread and
/// garbage coming back from it, so the audio thread never allocates or frees).
pub struct Spsc<T> {
    buf: Box<[UnsafeCell<std::mem::MaybeUninit<T>>]>,
    mask: usize,
    w: AtomicUsize,
    r: AtomicUsize,
}
unsafe impl<T: Send> Send for Spsc<T> {}
unsafe impl<T: Send> Sync for Spsc<T> {}
impl<T> Spsc<T> {
    pub fn new(min_cap: usize) -> Spsc<T> {
        let cap = min_cap.max(2).next_power_of_two();
        let v: Vec<UnsafeCell<std::mem::MaybeUninit<T>>> = (0..cap).map(|_| UnsafeCell::new(std::mem::MaybeUninit::uninit())).collect();
        Spsc { buf: v.into_boxed_slice(), mask: cap - 1, w: AtomicUsize::new(0), r: AtomicUsize::new(0) }
    }
    /// Producer side; gives the value back when the queue is full.
    pub fn push(&self, v: T) -> Result<(), T> {
        let w = self.w.load(Ordering::Relaxed);
        if w.wrapping_sub(self.r.load(Ordering::Acquire)) > self.mask {
            return Err(v);
        }
        unsafe { (*self.buf[w & self.mask].get()).write(v) };
        self.w.store(w.wrapping_add(1), Ordering::Release);
        Ok(())
    }
    /// Consumer side.
    pub fn pop(&self) -> Option<T> {
        let r = self.r.load(Ordering::Relaxed);
        if r == self.w.load(Ordering::Acquire) {
            return None;
        }
        let v = unsafe { (*self.buf[r & self.mask].get()).assume_init_read() };
        self.r.store(r.wrapping_add(1), Ordering::Release);
        Some(v)
    }
}
impl<T> Drop for Spsc<T> {
    fn drop(&mut self) {
        while self.pop().is_some() {}
    }
}

#!/bin/bash
# 15.3: the browser with a large library:  jbig.sh [N]   (default 20000; 50000 is the size the browser is made for)
cd "$(dirname "$0")"; N=${1:-20000}; RC=0
[ -f /tmp/media/wrongtag.mp3 ] || python3 make_media.py
rm -rf /tmp/jt/cfg /tmp/jt/big; mkdir -p /tmp/jt/cfg
# the library of 12.5 (one large library.json) is taken over; 12.5 itself could not save more than about 10 000 tracks
NO=$(( N < 20000 ? N : 20000 ))
python3 gen_library.py $NO /tmp/jt/cfg --old --files /tmp/jt/big /tmp/media/kick126.flac || exit 1
J11_N=$NO J11_PHASE=0 bash ./jrun.sh j11.py keep || RC=1
rm -rf /tmp/jt/cfg /tmp/jt/big; mkdir -p /tmp/jt/cfg
python3 gen_library.py $N /tmp/jt/cfg --files /tmp/jt/big /tmp/media/kick126.flac || exit 1
J11_N=$N J11_PHASE=1 bash ./jrun.sh j11.py keep || RC=1
J11_N=$N J11_PHASE=2 bash ./jrun.sh j11.py keep || RC=1
rm -rf /tmp/jt/big
[ $RC = 0 ] && echo "LARGE LIBRARY ($N): ALL PASS" || echo "LARGE LIBRARY ($N): HAS FAILURES"
exit $RC

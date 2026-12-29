#!/bin/bash
# 15.3: the large-library test against the WINDOWS package under Wine:  jbig_wine.sh PKG_DIR [N]   (default 20000)
# Wine is several times slower than Windows at files and at drawing: the time limits are four times longer (J11_SCALE).
cd "$(dirname "$0")"; PKG=$1; N=${2:-20000}; RC=0
export J11_N=$N J11_SCALE=${J11_SCALE:-4}
rm -rf /tmp/jt/cfg /tmp/jt/big; mkdir -p /tmp/jt/cfg
python3 gen_library.py $N /tmp/jt/cfg --old --files /tmp/jt/big /tmp/media/kick126.flac --seen 'Z:/tmp/jt/big' || exit 1
bash ./jrun_wine.sh "$PKG" j11.py+keep+p0 || RC=1
rm -rf /tmp/jt/cfg /tmp/jt/big; mkdir -p /tmp/jt/cfg
python3 gen_library.py $N /tmp/jt/cfg --files /tmp/jt/big /tmp/media/kick126.flac --seen 'Z:/tmp/jt/big' || exit 1
bash ./jrun_wine.sh "$PKG" j11.py+keep j11.py+keep+p2 || RC=1
rm -rf /tmp/jt/big
[ $RC = 0 ] && echo "LARGE LIBRARY UNDER WINE ($N): ALL PASS" || echo "LARGE LIBRARY UNDER WINE ($N): HAS FAILURES"
exit $RC

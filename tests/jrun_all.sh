#!/bin/bash
# All tests of the Java window (about 5 minutes): engine with the NULL device + window under Xvfb.
cd "$(dirname "$0")"; RC=0
bash ./jrun.sh j1.py || RC=1
bash ./jrun.sh j2.py || RC=1
bash ./jrun.sh j3.py keep || RC=1
J3_PHASE=2 bash ./jrun.sh j3.py keep || RC=1
bash ./jrun.sh j5.py || RC=1          # remote for phones / tablets, network MIDI
J6_PHASE=1 bash ./jrun.sh j6.py || RC=1                 # 12.3: jog settings SENS and ACCEL
J6_PHASE=2 bash ./jrun.sh j6.py keep || RC=1            # ... kept over a restart
J7_PHASE=1 bash ./jrun.sh j7.py || RC=1                 # 12.4: playlists, library, limit of decoded sound
J7_PHASE=2 bash ./jrun.sh j7.py keep || RC=1            # ... the library after a restart
J8_PHASE=1 bash ./jrun.sh j8.py || RC=1                 # 12.5: key, loudness, tags
python3 -c "import json; json.dump(json.load(open('/tmp/jt/j8-old.json'))['S'], open('/tmp/jt/cfg/library.json','w'))"; rm -f /tmp/jt/cfg/collection.json /tmp/jt/cfg/collection.json.bak /tmp/jt/cfg/collection.wave     # 15.3: only library.json as 12.5 wrote it, + three tracks as 12.4 saved them
J8_PHASE=2 bash ./jrun.sh j8.py keep || RC=1            # ... after a restart; an old library is filled in
J10_PHASE=1 bash ./jrun.sh j10.py || RC=1               # 15.3: browser - columns, order, search, filters, save errors
J10_PHASE=2 bash ./jrun.sh j10.py keep || RC=1          # ... after a restart
python3 -c "p='/tmp/jt/cfg/collection.json'; d=open(p,'rb').read(); open(p,'wb').write(d[:len(d)*2//3])"                 # the file is cut in the middle
J10_PHASE=3 bash ./jrun.sh j10.py keep || RC=1          # ... the copy of the session before is taken
for f in collection.json collection.json.bak; do echo 'not a library' > /tmp/jt/cfg/$f; done
J10_PHASE=4 bash ./jrun.sh j10.py keep || RC=1          # ... nothing usable: empty library, the program still works
J9_PHASE=1 DJM_JOPTS="--splash 40" bash ./jrun.sh j9.py || RC=1     # 12.5.1: start animation (held long, ended by a click), icon
J9_PHASE=2 DJM_JOPTS="--splash 2" bash ./jrun.sh j9.py || RC=1      # ... as a normal start: ends by itself after two rounds
[ $RC = 0 ] && echo "JAVA WINDOW: ALL PASS" || echo "JAVA WINDOW: HAS FAILURES"
exit $RC

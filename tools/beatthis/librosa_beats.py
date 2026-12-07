import sys, numpy as np, librosa
for path in sys.argv[1:]:
    y = np.fromfile(path, dtype='<f4')
    tempo, beats = librosa.beat.beat_track(y=y, sr=48000, units='time')
    open(path[:-4] + '.beats', 'w').write('\n'.join('%.3f' % b for b in beats))
    print(path.split('/')[-1], float(np.atleast_1d(tempo)[0]), len(beats), flush=True)

import sys, numpy as np, soxr, subprocess, os
from beat_this.inference import Audio2Beats
out = sys.argv[1]; songs = sys.argv[2:]
sr = 48000
def click(f, n=int(0.03 * sr)):
    t = np.arange(n) / sr
    return np.sin(2 * np.pi * f * t) * np.exp(-t * 120)
lo, hi = click(1000), click(1600)
for model in ['small0', 'final0']:
    a2b = Audio2Beats(checkpoint_path=model, device='cpu')
    for path in songs:
        y = np.fromfile(path, dtype='<f4').astype(np.float64)
        beats, downbeats = a2b(y, sr)
        mix = y * 0.8
        dset = set(np.round(downbeats, 3))
        for b in beats:
            i = int(b * sr); c = hi if round(b, 3) in dset else lo
            j = min(len(mix), i + len(c)); mix[i:j] += 0.35 * c[: j - i]
        name = os.path.basename(path)[:-4]
        wav = f'{out}/{name}-{model}.f32'
        np.clip(mix, -1, 1).astype('<f4').tofile(wav)
        subprocess.run(['ffmpeg', '-v', 'error', '-y', '-f', 'f32le', '-ar', str(sr), '-ac', '1', '-i', wav, '-b:a', '192k', f'{out}/{name}-{model}.mp3'], check=True)
        os.remove(wav)
        gaps = np.diff(beats)
        print(f'{name} {model}: {len(beats)} beats, {len(downbeats)} downbeats, median {60 / np.median(gaps):.1f} BPM, gaps sd {np.std(gaps) * 1000:.0f} ms', flush=True)

# References for Harmony's Kotlin port of Beat This!'s input and output (see docs/NOTES.md, "Beat This! in Harmony"):
#   reference.py synthetic OUT.bin        torchaudio's log-mel spectrogram of a fixed test signal at 22.05 kHz (signal() below,
#                                         rebuilt in BeatThisInputTest) and of the same signal at 48 kHz through soxr, for the
#                                         JVM unit test (app/src/test/resources/beatthis/).
#   reference.py song SONG OUT_PREFIX     a real song through the reference pipeline (ffmpeg decode, channel mean, soxr to 22.05 kHz,
#                                         LogMelSpect, small0, minimal postprocessing): OUT_PREFIX.spect (float32 frames x 128),
#                                         OUT_PREFIX.beats (float32 seconds) and OUT_PREFIX.logits (float32 per frame).
import subprocess, sys, numpy as np, soxr, torch
from beat_this.preprocessing import LogMelSpect
from beat_this.inference import load_model, split_predict_aggregate
from beat_this.model.postprocessor import Postprocessor

def signal(rate, seconds=3.0):
    # Tones, a sweep and clicks: deterministic, covers the whole band, no randomness to match across languages.
    t = np.arange(int(rate * seconds), dtype=np.float64) / rate
    x = 0.3 * np.sin(2 * np.pi * 220 * t) + 0.2 * np.sin(2 * np.pi * 3520 * t) + 0.1 * np.sin(2 * np.pi * (50 * t + 1500 * t * t))
    clicks = (np.floor(t * 4) != np.floor((t - 1 / rate) * 4)).astype(np.float64)
    return x + 0.5 * clicks

if sys.argv[1] == 'synthetic':
    mel = LogMelSpect()
    a = mel(torch.tensor(signal(22050), dtype=torch.float32)).numpy()
    b = mel(torch.tensor(soxr.resample(signal(48000), 48000, 22050), dtype=torch.float32)).numpy()
    with open(sys.argv[2], 'wb') as f:
        np.array([a.shape[0], b.shape[0]], dtype='<i4').tofile(f)
        a.astype('<f4').tofile(f); b.astype('<f4').tofile(f)
    print('frames', a.shape, b.shape)
else:
    song, out = sys.argv[2], sys.argv[3]
    # The mean of the channels, as Beat This! (and Harmony) does: ffmpeg's own -ac 1 mixes at (L + R) / sqrt(2), 3 dB louder.
    pcm = subprocess.run(['ffmpeg', '-v', 'error', '-i', song, '-f', 'f32le', '-'], capture_output=True, check=True).stdout
    info = subprocess.run(['ffprobe', '-v', 'error', '-select_streams', 'a:0', '-show_entries', 'stream=sample_rate,channels', '-of', 'csv=p=0', song],
                          capture_output=True, text=True, check=True).stdout.strip().split(',')
    rate, channels = int(info[0]), int(info[1])
    y = np.frombuffer(pcm, dtype='<f4').astype(np.float64).reshape(-1, channels).mean(1)
    spect = LogMelSpect()(torch.tensor(soxr.resample(y, rate, 22050), dtype=torch.float32))
    model = load_model('small0', device='cpu').eval()
    with torch.inference_mode():
        pred = split_predict_aggregate(spect, chunk_size=1500, border_size=6, overlap_mode='keep_first', model=model)
    beats, _ = Postprocessor('minimal')(pred['beat'], pred['downbeat'])
    spect.numpy().astype('<f4').tofile(out + '.spect')
    np.asarray(beats, dtype='<f4').tofile(out + '.beats')
    pred['beat'].numpy().astype('<f4').tofile(out + '.logits')
    print(song, 'rate', rate, 'frames', spect.shape[0], 'beats', len(beats), 'first', np.round(beats[:4], 2))

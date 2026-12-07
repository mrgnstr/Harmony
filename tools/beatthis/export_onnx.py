import sys, time, numpy as np, torch, onnxruntime as ort
from beat_this.inference import load_model
from beat_this.preprocessing import LogMelSpect
out = sys.argv[1]
class Wrap(torch.nn.Module):
    def __init__(self, m): super().__init__(); self.m = m
    def forward(self, spect):
        p = self.m(spect)
        return torch.stack([p["beat"], p["downbeat"]], dim=-1)
# A real song's spectrogram (bad guy), 22.05 kHz mono as Beat This! expects.
y = np.fromfile(sys.argv[2], dtype='<f4')
import soxr
y = soxr.resample(y.astype(np.float64), 48000, 22050).astype(np.float32)
spect = LogMelSpect()(torch.tensor(y))
print('spect', tuple(spect.shape))
spect.numpy().astype('<f4').tofile(f'{out}/badguy.spect')
chunk = spect[:1500].unsqueeze(0)
for name in ['small0', 'final0']:
    m = load_model(name).eval()
    w = Wrap(m)
    with torch.inference_mode():
        ref = w(chunk).numpy()
    t = time.time()
    torch.onnx.export(w, (chunk,), f'{out}/{name}.onnx', input_names=['spect'], output_names=['logits'], opset_version=17, dynamo=False)
    sess = ort.InferenceSession(f'{out}/{name}.onnx')
    got = sess.run(None, {'spect': chunk.numpy()})[0]
    t0 = time.time(); 
    for _ in range(3): sess.run(None, {'spect': chunk.numpy()})
    dt = (time.time() - t0) / 3
    import os
    print(name, 'params', sum(p.numel() for p in m.parameters()), 'onnx MB %.1f' % (os.path.getsize(f'{out}/{name}.onnx') / 1e6),
          'max |onnx - torch| %.5f' % np.abs(got - ref).max(), 'desktop %.2f s per 30 s chunk' % dt)

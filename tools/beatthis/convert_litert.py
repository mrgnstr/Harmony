# Converts Beat This! small0 to LiteRT for the app (app/src/main/assets/beatthis/small0.tflite): straight from PyTorch with
# litert-torch, fixed input 1 x 1500 x 128 (one chunk), output 1 x 1500 x 2 (beat and downbeat logits), fp32, the model as is.
# Checked against PyTorch on the first chunk of SONG.spect (from reference.py), within 1e-4.
#   convert_litert.py SONG.spect OUT.tflite
# Needs Python 3.12 (litert-torch had no 3.14 build), torch < 2.15 and jax < 0.8 (newer jax emits an op the converter rejects):
#   uv venv -p 3.12 venv && uv pip install "torch<2.15" "torchaudio<2.15" --index-url https://download.pytorch.org/whl/cpu
#   uv pip install "torch<2.15" "git+https://github.com/CPJKU/beat_this.git" litert-torch "jax<0.8" "jaxlib<0.8" soxr \
#       --extra-index-url https://download.pytorch.org/whl/cpu --index-strategy unsafe-best-match
import sys, numpy as np, torch, litert_torch
from beat_this.inference import load_model

class Wrap(torch.nn.Module):
    def __init__(self, m): super().__init__(); self.m = m
    def forward(self, spect):
        p = self.m(spect)
        return torch.stack([p["beat"], p["downbeat"]], dim=-1)

spect = np.fromfile(sys.argv[1], dtype='<f4').reshape(-1, 128)
chunk = torch.tensor(spect[:1500]).unsqueeze(0)
w = Wrap(load_model('small0', device='cpu').eval()).eval()
with torch.no_grad():
    ref = w(chunk).numpy()
edge = litert_torch.convert(w, (chunk,))
got = np.asarray(edge(chunk))
diff = np.abs(got - ref).max()
print('max |litert - torch| %.6f' % diff)
assert diff < 1e-4
edge.export(sys.argv[2])

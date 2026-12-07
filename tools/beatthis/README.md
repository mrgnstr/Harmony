# Beat This! tools

Scripts used to evaluate [Beat This!](https://github.com/CPJKU/beat_this) (CPJKU, ISMIR 2024, MIT code and weights) as a
replacement for Harmony's own tempo analysis, and to make and check the model the app ships. Not part of the build. See
docs/NOTES.md, "Beat This! evaluation" and "Beat This! in Harmony".

Setup (a throwaway venv; torchaudio must come from the same CPU index as torch):

    python3 -m venv venv
    venv/bin/pip install torch torchaudio --index-url https://download.pytorch.org/whl/cpu
    venv/bin/pip install "git+https://github.com/CPJKU/beat_this.git" onnx onnxruntime onnxscript soxr librosa soundfile

Songs are 48 kHz mono float32 raw files: `ffmpeg -i song.flac -ac 1 -ar 48000 -f f32le song.raw` (note: `-ac 1` mixes 3 dB louder
than Beat This!'s own channel mean; `reference.py` averages the channels itself).

- `export_onnx.py OUT_DIR SONG.raw`: exports `small0` and `final0` to ONNX (fixed input 1 x 1500 x 128), checks them against
  PyTorch, and writes the song's spectrogram (`badguy.spect`) for the device speed test. Then save each model's first-chunk
  output as `<model>.ref` (see the NOTES entry). (Its device test, BeatThisSpeedDeviceTest, went with ONNX Runtime.)
- `click_tracks.py OUT_DIR SONG.raw...`: MP3s of each song with a click on every beat of each model (high click = downbeat).
- `librosa_beats.py SONG.raw...`: librosa's beats as `.beats` files next to the songs (reference for the unit tests'
  HAPTIC_SONGS reports).

Harmony's model and its checks (2026-12-07):

- `convert_litert.py SONG.spect OUT.tflite`: small0 to LiteRT, as is (fp32, fixed 1 x 1500 x 128), checked against PyTorch.
  This made `app/src/main/assets/beatthis/small0.tflite`. Its header lists the Python setup it needs (3.12, older torch and jax).
- `reference.py synthetic OUT.bin`: torchaudio's spectrogram of a fixed test signal, for `BeatThisInputTest`
  (`app/src/test/resources/beatthis/synthetic.bin`).
- `reference.py song SONG OUT_PREFIX`: a real song through the reference pipeline (spectrogram, logits, beats), for
  `BeatThisDeviceTest`: copy `OUT_PREFIX.beats` to `app/build/beatthis-assets/beatthis/` (see the test).

The ONNX export and ONNX Runtime were dropped for LiteRT (CPU): smaller (2-2.5 MB per ABI instead of 12-14) and faster on the
11T (7.5 s for bad guy against 8.8). The NPU and GPU paths were tried and don't take this model (NOTES).

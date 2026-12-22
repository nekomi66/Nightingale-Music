# Automix models

These ONNX files were copied from the original Nightingale repository's releases:

- Source: https://github.com/kushagrasinghx/Nightingale/releases/tag/v1.11.1
- `model_beat_this_final0_q8.onnx` — SHA256 `7801f9c1adfd5ff193f37ececa3320bf1fda1ddee2bf7de341cea4c25ffd0acd`
- `model_vocals_umxhq_int8.onnx` — SHA256 `a2be987b55a29bc149d3a6ae99b08175d81f85ee292a8ea21f96c3a473bc94cb`
- `model_stems_scnet_q8.onnx` — SHA256 `2b7ea1b451dc18a4c51d25ffbd4e4b3d4570bd9a1798425ba421f05b29abede5`

The Android client currently downloads the beat and vocals models from these
files via the repository's raw URL; the stems model is kept here as an upstream
asset for future DSP features.

The original project is GPL-3.0; keep this attribution with the files.

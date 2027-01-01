`eraser.tflite` makes up what is behind something removed from a photo. It is Big-LaMa by Roman Suvorov and others
(Apache License 2.0, https://github.com/advimman/lama), converted to LiteRT
(https://huggingface.co/AtlasPilotPuppy1/big-lama-gpu-litert, revision ba8c6d1) and changed by Darkloom: its weights
are stored as 8-bit numbers, except in the first three layers, which would change the colours.
It was trained on Places2, whose terms allow its pictures for non-commercial research and education only. The authors
of Big-LaMa do not say what that means for the model.

To use another model, replace the file and change `EraserModel.kt`.

`subject.tflite` finds the subject of a photo. It is U²-Net by Xuebin Qin and others (Apache License 2.0,
https://github.com/xuebinqin/U-2-Net), converted by the LiteRT community
(https://huggingface.co/litert-community/U-2-Net, revision e013d88) and changed by Darkloom: its weights are
stored as 8-bit numbers, which halves the size.

To use another model, replace the file and the numbers in `SubjectModel.kt`.

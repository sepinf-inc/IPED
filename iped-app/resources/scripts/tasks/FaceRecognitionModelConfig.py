"""
Face recognition model URLs and file paths.

This file centralizes all model download URLs and expected file names
so they can be updated in one place. Used by FaceRecognitionProcess.py
and download_insightface_models.py.
"""

# ── AuraFace mode (default — fully open-source) ──────────────────────────

# RetinaFace-R50 detection model (MIT license)
# Source: biubug6/Pytorch_Retinaface, ONNX export hosted by HivisionIDPhotos
RETINAFACE_R50_URL = 'https://github.com/Zeyi-Lin/HivisionIDPhotos/releases/download/pretrained-model/retinaface-resnet50.onnx'
RETINAFACE_R50_FILE = 'retinaface-resnet50.onnx'

# RetinaFace-MobileNetV2 detection model (MIT license), much faster on CPU
# Source: https://github.com/yakhyo/retinaface-pytorch
RETINAFACE_MV2_URL = 'https://github.com/yakhyo/retinaface-pytorch/releases/download/v0.0.1/retinaface_mv2.onnx'
RETINAFACE_MV2_FILE = 'retinaface_mv2.onnx'

# Detection models of the auraface mode: name -> (URL, file, label)
DEFAULT_DETECTION_MODEL = 'mobilenetv2'
DETECTION_MODELS = {
    'mobilenetv2': (RETINAFACE_MV2_URL, RETINAFACE_MV2_FILE, 'RetinaFace-MobileNetV2 detection model (~12 MB)'),
    'resnet50': (RETINAFACE_R50_URL, RETINAFACE_R50_FILE, 'RetinaFace-R50 detection model (~104 MB)'),
}

# AuraFace-v1 recognition model (Apache 2.0 license)
# Source: https://huggingface.co/fal/AuraFace-v1
AURAFACE_REC_URL = 'https://huggingface.co/fal/AuraFace-v1/resolve/main/glintr100.onnx'
AURAFACE_REC_FILE = 'glintr100.onnx'

# INT8 versions of the models above, used only on CPU, where they are 2 to 3 times faster:
# original file -> (URL, file, label). The features of a face got by the INT8 and by the
# original recognition model can be compared to each other.
INT8_BASE_URL = 'https://github.com/sepinf-inc/IPED/releases/download/face-models-int8-v1/'
RETINAFACE_MV2_INT8_FILE = 'retinaface_mv2_int8.onnx'
AURAFACE_REC_INT8_FILE = 'glintr100_int8.onnx'
INT8_MODELS = {
    RETINAFACE_MV2_FILE: (INT8_BASE_URL + RETINAFACE_MV2_INT8_FILE, RETINAFACE_MV2_INT8_FILE,
                          'RetinaFace-MobileNetV2 INT8 detection model (~4 MB)'),
    AURAFACE_REC_FILE: (INT8_BASE_URL + AURAFACE_REC_INT8_FILE, AURAFACE_REC_INT8_FILE,
                        'AuraFace-v1 INT8 recognition model (~105 MB)'),
}

# Subdirectory under model_dir/models/ for auraface models
AURAFACE_SUBDIR = 'auraface'

SUPPORTED_MODELS = ('auraface', 'buffalo_l', 'buffalo_s')
EXECUTION_PROVIDERS = ('auto', 'cpu', 'cuda')

# Pin the distributed bytes as well as the download locations. A partial or
# replaced download must never be accepted as a model on the next startup.
MODEL_INTEGRITY = {
    RETINAFACE_R50_FILE: (109458296, '40f825cf7dd0a88b26fb61db9a3aaedc2cad35162091113f4017b3c26a4f792d'),
    RETINAFACE_MV2_FILE: (12506811, '3ca44c045651cabeed1193a1fae8946ad1f3a55da8fa74b341feab5a8319f757'),
    AURAFACE_REC_FILE: (260694151, 'a7933ea5330113b01c9b60351d8f4c33003f145d8470ac5f0e52ee2effe25c60'),
    RETINAFACE_MV2_INT8_FILE: (3605646, 'd6361c000a9efb886bbca779730e9a8c2690ba9fedc5d96e8f6afaa3d1f4453e'),
    AURAFACE_REC_INT8_FILE: (104563340, '1eec1c30ab18885980b7f97caf32084d01910337b342bcb77a0b94f617664994'),
}


def valid_model_file(path, expected_size, expected_sha256):
    """Check cached and newly downloaded bytes without importing ML libraries."""
    import hashlib
    import os
    try:
        if os.path.getsize(path) != expected_size:
            return False
        digest = hashlib.sha256()
        with open(path, 'rb') as stream:
            for block in iter(lambda: stream.read(1024 * 1024), b''):
                digest.update(block)
        return digest.hexdigest() == expected_sha256
    except FileNotFoundError:
        return False


def download_file(url, dest_path, label=None, expected_size=None, expected_sha256=None):
    """Atomically install a verified model, shared by online and offline setup."""
    import os
    import ssl
    import sys
    import tempfile
    import urllib.request

    if expected_size is None or expected_sha256 is None:
        expected_size, expected_sha256 = MODEL_INTEGRITY[os.path.basename(dest_path)]
    if valid_model_file(dest_path, expected_size, expected_sha256):
        return dest_path
    directory = os.path.dirname(os.path.abspath(dest_path))
    os.makedirs(directory, exist_ok=True)
    if label:
        print('Downloading ' + label + '...', file=sys.stderr, flush=True)
    fd, temporary = tempfile.mkstemp(dir=directory, suffix='.tmp')
    os.close(fd)
    try:
        # Windows can have two certificates of the same authority, one of them signed by a root that is not
        # installed. Before Python 3.13 the verification fails if that one is found first, which is random.
        context = ssl.create_default_context()
        context.verify_flags |= getattr(ssl, 'VERIFY_X509_PARTIAL_CHAIN', 0x80000)
        urllib.request.install_opener(urllib.request.build_opener(urllib.request.HTTPSHandler(context=context)))
        urllib.request.urlretrieve(url, temporary)
        if not valid_model_file(temporary, expected_size, expected_sha256):
            raise ValueError('Downloaded model failed size/SHA-256 verification: ' + dest_path)
        try:
            os.replace(temporary, dest_path)
        except (FileExistsError, PermissionError):
            # A concurrent worker can finish first on Windows. Another reader
            # may hold its verified file without delete sharing, preventing a
            # replacement even though the desired bytes are already present.
            if not valid_model_file(dest_path, expected_size, expected_sha256):
                raise
        return dest_path
    finally:
        try:
            os.remove(temporary)
        except FileNotFoundError:
            pass

'''
# External process used by FaceRecognitionTask.py for face detection + recognition.
# Supports two modes:
#   - 'auraface': Standalone RetinaFace detection (MIT) + AuraFace recognition (Apache 2.0)
#   - 'buffalo_l'/'buffalo_s': InsightFace full pipeline (non-commercial license)
'''
import sys
stdout = sys.stdout
if __name__ == '__main__':
    sys.stdout = sys.stderr

import os
import math
import time
from contextlib import redirect_stdout

# Python embedded in IPED on Windows doesn't include the folder of the script in sys.path
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from FaceRecognitionModelConfig import (
    AURAFACE_REC_URL, AURAFACE_REC_FILE, AURAFACE_SUBDIR, INT8_MODELS,
    DETECTION_MODELS, DEFAULT_DETECTION_MODEL,
    SUPPORTED_MODELS, EXECUTION_PROVIDERS, download_file,
)

_dll_directory_handles = []
_dll_search_paths = set()


def expose_nvidia_dll_directories():
    """Make cuDNN's lazily loaded component DLLs discoverable on Windows."""
    if os.name != 'nt':
        return
    import importlib.util
    from pathlib import Path
    spec = importlib.util.find_spec('nvidia')
    if spec is None:
        return
    for root in spec.submodule_search_locations or []:
        for directory in Path(root).glob('*/bin'):
            path = str(directory.resolve())
            if path in _dll_search_paths:
                continue
            # cuDNN also uses LoadLibrary at inference time; ORT preload_dlls
            # alone does not preload every component in newer cuDNN releases.
            if hasattr(os, 'add_dll_directory'):
                _dll_directory_handles.append(os.add_dll_directory(path))
            os.environ['PATH'] = path + os.pathsep + os.environ.get('PATH', '')
            _dll_search_paths.add(path)


def preload_runtime_dlls(runtime, execution_provider):
    if execution_provider != 'cpu':
        expose_nvidia_dll_directories()
    if execution_provider != 'cpu' and hasattr(runtime, 'preload_dlls'):
        # ORT's diagnostic prints must not enter the subprocess response stream.
        with redirect_stdout(sys.stderr):
            runtime.preload_dlls()


def get_gpu_memory():
    """Return the total memory (MB) of the first CUDA device, or 0 if there is no device available."""
    import ctypes
    try:
        cuda = ctypes.CDLL('nvcuda.dll' if os.name == 'nt' else 'libcuda.so.1')
        device, memory = ctypes.c_int(), ctypes.c_size_t()
        if (cuda.cuInit(0) == 0 and cuda.cuDeviceGet(ctypes.byref(device), 0) == 0 and
                cuda.cuDeviceTotalMem_v2(ctypes.byref(memory), device) == 0):
            return memory.value >> 20
    except (OSError, AttributeError):
        pass
    return 0


# Smallest ONNX model (y = Identity(x)), only to check if CUDA can be loaded
TEST_MODEL = bytes.fromhex(
    '08083a370a100a017812017922084964656e746974791201675a0f0a0178120a'
    '0a08080112040a020801620f0a0179120a0a08080112040a0208014202100d')


def loads_cuda(runtime):
    """Check if the libraries of CUDA and cuDNN can be loaded. If not, ONNX Runtime silently uses the CPU."""
    try:
        session = runtime.InferenceSession(TEST_MODEL, providers=['CUDAExecutionProvider'])
        return 'CUDAExecutionProvider' in session.get_providers()
    except Exception:
        return False


def requested_providers(runtime, execution_provider):
    if execution_provider not in EXECUTION_PROVIDERS:
        raise ValueError('executionProvider must be auto, cpu or cuda')
    available = runtime.get_available_providers()
    if execution_provider == 'cpu':
        return ['CPUExecutionProvider']
    # The provider is listed whenever the GPU package is installed, even if there is no GPU
    if 'CUDAExecutionProvider' in available and get_gpu_memory() > 0 and loads_cuda(runtime):
        return ['CUDAExecutionProvider', 'CPUExecutionProvider']
    if execution_provider == 'cuda':
        raise RuntimeError('CUDA execution requested, but the GPU, CUDAExecutionProvider or its libraries are unavailable; '
                           'check the NVIDIA driver and install onnxruntime-gpu and its CUDA/cuDNN dependencies')
    print('CUDA unavailable; using CPUExecutionProvider.', file=sys.stderr, flush=True)
    return ['CPUExecutionProvider']


def session_provider_options(providers):
    """Keep float32 detector landmarks consistent across CPU and CUDA execution."""
    return [{'use_tf32': '0'} if provider == 'CUDAExecutionProvider' else {} for provider in providers]


def check_dependencies(model_name, execution_provider):
    """Return the provider that will be used and the total memory (MB) of the GPU, or 0 on CPU."""
    import importlib
    if model_name not in SUPPORTED_MODELS:
        raise ValueError('Unsupported face model: ' + model_name)
    for module in ('numpy', 'cv2', 'PIL', 'onnxruntime'):
        importlib.import_module(module)
    if model_name != 'auraface':
        importlib.import_module('insightface.app')
    runtime = importlib.import_module('onnxruntime')
    preload_runtime_dlls(runtime, execution_provider)
    provider = requested_providers(runtime, execution_provider)[0]
    return provider, get_gpu_memory() if provider == 'CUDAExecutionProvider' else 0


if __name__ == '__main__' and '--check-dependencies' in sys.argv:
    import argparse
    parser = argparse.ArgumentParser(description='Check face worker dependencies without loading models.')
    parser.add_argument('--check-dependencies', action='store_true')
    parser.add_argument('--model', choices=SUPPORTED_MODELS, default='auraface')
    parser.add_argument('--execution-provider', choices=EXECUTION_PROVIDERS, default='auto')
    args = parser.parse_args()
    try:
        print(*check_dependencies(args.model, args.execution_provider), file=stdout)
    except Exception as error:
        package = 'onnxruntime' if args.execution_provider == 'cpu' else 'onnxruntime-gpu'
        extra = ' insightface' if args.model != 'auraface' else ''
        print('Face recognition dependencies unavailable: ' + str(error), file=sys.stderr)
        print('Install into this Python: python -m pip install numpy opencv-python pillow ' + package + extra, file=sys.stderr)
        sys.exit(1)
    sys.exit(0)

import onnxruntime
from onnxruntime.capi import _pybind_state as ort_state
import cv2
import PIL
import PIL.ImageFile
from PIL import Image
import numpy as np

PIL.ImageFile.LOAD_TRUNCATED_IMAGES = True

terminate = 'terminate_process'
imgError = "image_error"
ping = "ping"
video = "video"

# Prefix of the messages that must be shown in the log (must match FaceRecognitionTask.py)
warning = "WARNING: "

max_files = 2000
processed_files = 0

# Standard ArcFace 5-point reference landmarks for 112x112 alignment
ARCFACE_REF = np.array([
    [38.2946, 51.6963],   # left eye
    [73.5318, 51.5014],   # right eye
    [56.0252, 71.7366],   # nose tip
    [41.5493, 92.3655],   # left mouth corner
    [70.7299, 92.2041],   # right mouth corner
], dtype=np.float32)

# Larger batches use much more memory and are not faster on CPU. On GPU, batches of variable size are very slow.
RECOGNITION_BATCH_SIZE = 4

# Larger images are not supported by cv2.warpAffine
OPENCV_MAX_WARP_SIZE = 32767

RETINAFACE_MIN_SIZES = [[16, 32], [64, 128], [256, 512]]
RETINAFACE_STEPS = [8, 16, 32]
RETINAFACE_VARIANCE = [0.1, 0.2]
RETINAFACE_NMS_THRESH = 0.4
RETINAFACE_MEAN = np.array([104.0, 117.0, 123.0], dtype=np.float32)
# Enlarging small images more than this is expensive and mostly adds faces too small to be recognized
RETINAFACE_MAX_UPSCALE = 2

# Cache for prior boxes keyed by (height, width)
_prior_box_cache = {}


def generate_prior_boxes(h, w):
    """Generate anchor/prior boxes for RetinaFace. Cached per (h, w)."""
    key = (h, w)
    if key in _prior_box_cache:
        return _prior_box_cache[key]

    anchors = []
    for step, min_sizes in zip(RETINAFACE_STEPS, RETINAFACE_MIN_SIZES):
        rows = (np.arange((h + step - 1) // step) + 0.5) * step / h
        cols = (np.arange((w + step - 1) // step) + 0.5) * step / w
        cy, cx, size = np.meshgrid(rows, cols, min_sizes, indexing='ij')
        anchors.append(np.stack([cx, cy, size / w, size / h], axis=-1).reshape(-1, 4))

    priors = np.concatenate(anchors).astype(np.float32)
    _prior_box_cache[key] = priors
    return priors


def decode_bboxes(loc, priors, variances):
    """Decode RetinaFace bbox regressions to [x1, y1, x2, y2]."""
    boxes = np.concatenate([
        priors[:, :2] + loc[:, :2] * variances[0] * priors[:, 2:],
        priors[:, 2:] * np.exp(loc[:, 2:] * variances[1]),
    ], axis=1)
    # center-size to corner form
    boxes[:, :2] -= boxes[:, 2:] / 2
    boxes[:, 2:] += boxes[:, :2]
    return boxes


def decode_landmarks(landms, priors, variances):
    """Decode RetinaFace 5-point landmark regressions."""
    decoded = np.zeros_like(landms)
    for i in range(5):
        decoded[:, i * 2] = priors[:, 0] + landms[:, i * 2] * variances[0] * priors[:, 2]
        decoded[:, i * 2 + 1] = priors[:, 1] + landms[:, i * 2 + 1] * variances[0] * priors[:, 3]
    return decoded


def nms(dets, thresh):
    """Greedy non-maximum suppression. dets: (N, 5) with [x1,y1,x2,y2,score]."""
    x1 = dets[:, 0]
    y1 = dets[:, 1]
    x2 = dets[:, 2]
    y2 = dets[:, 3]
    scores = dets[:, 4]

    areas = (x2 - x1) * (y2 - y1)
    order = scores.argsort()[::-1]
    keep = []

    while order.size > 0:
        i = order[0]
        keep.append(i)
        xx1 = np.maximum(x1[i], x1[order[1:]])
        yy1 = np.maximum(y1[i], y1[order[1:]])
        xx2 = np.minimum(x2[i], x2[order[1:]])
        yy2 = np.minimum(y2[i], y2[order[1:]])
        inter = np.maximum(0.0, xx2 - xx1) * np.maximum(0.0, yy2 - yy1)
        iou = inter / (areas[i] + areas[order[1:]] - inter)
        inds = np.where(iou <= thresh)[0]
        order = order[inds + 1]

    return keep


def uses_gpu(session):
    return 'CUDAExecutionProvider' in session.get_providers()


def detect_faces_in_tiles(session, input_name, img_bgr, det_size, score_thresh):
    """Run the detection in overlapping tiles, for images that should not be reduced to det_size.
    Returns the same as detect_faces_retinaface()."""
    h, w = img_bgr.shape[:2]
    overlap = det_size // 2
    # Faces larger than the overlap may not be complete in any tile, so take them from the reduced image
    faces = [face for face in detect_faces_retinaface(session, input_name, img_bgr, det_size, score_thresh)
             if max(face[0][2] - face[0][0], face[0][3] - face[0][1]) > overlap]
    for top in range(0, max(1, h - overlap), det_size - overlap):
        for left in range(0, max(1, w - overlap), det_size - overlap):
            tile = img_bgr[top:top + det_size, left:left + det_size]
            tile_h, tile_w = tile.shape[:2]
            for (x1, y1, x2, y2), kps, score in detect_faces_retinaface(session, input_name, tile, det_size, score_thresh):
                # Faces cut by the limits of this tile are complete in another one
                if ((x1 > 0 or left == 0) and (y1 > 0 or top == 0) and
                        (x2 < tile_w or left + tile_w == w) and (y2 < tile_h or top + tile_h == h)):
                    faces.append((np.array([x1 + left, y1 + top, x2 + left, y2 + top]), kps + (left, top), score))
    if not faces:
        return []
    dets = np.array([(*bbox, score) for bbox, _, score in faces], dtype=np.float32)
    return [faces[i] for i in nms(dets, RETINAFACE_NMS_THRESH)]


def detect_faces_retinaface(session, input_name, img_bgr, det_size, score_thresh):
    """Run standalone RetinaFace detection.
    Returns list of (bbox_xyxy, landmarks_5x2, score) tuples."""
    orig_h, orig_w = img_bgr.shape[:2]

    # Resize to fit in det_size x det_size
    scale_ratio = min(det_size / orig_w, det_size / orig_h, RETINAFACE_MAX_UPSCALE)
    new_w = max(1, int(orig_w * scale_ratio))
    new_h = max(1, int(orig_h * scale_ratio))
    resized = cv2.resize(img_bgr, (new_w, new_h), interpolation=cv2.INTER_LINEAR)

    # Pad only to a multiple of the largest step, as the cost is proportional to the input area.
    # But a GPU needs a fixed size, as each change of the input size may take more than one second.
    step = det_size if uses_gpu(session) else RETINAFACE_STEPS[-1]
    pad_w = (new_w + step - 1) // step * step
    pad_h = (new_h + step - 1) // step * step
    padded = np.zeros((pad_h, pad_w, 3), dtype=np.float32)
    padded[:new_h, :new_w, :] = resized.astype(np.float32)

    # Normalize: subtract mean
    padded -= RETINAFACE_MEAN

    # HWC -> NCHW
    blob = padded.transpose(2, 0, 1)[np.newaxis, ...]

    # Inference
    outputs = session.run(None, {input_name: blob})
    loc, conf, landms = outputs[0][0], outputs[1][0], outputs[2][0]

    # Filter by score
    scores = conf[:, 1]
    mask = scores > score_thresh
    if not mask.any():
        return []
    scores = scores[mask]

    # Decode, using the priors for the padded size
    priors = generate_prior_boxes(pad_h, pad_w)[mask]
    boxes = decode_bboxes(loc[mask], priors, RETINAFACE_VARIANCE)
    landmarks = decode_landmarks(landms[mask], priors, RETINAFACE_VARIANCE)

    # Scale boxes and landmarks to padded image coords
    boxes[:, 0::2] *= pad_w
    boxes[:, 1::2] *= pad_h
    landmarks[:, 0::2] *= pad_w
    landmarks[:, 1::2] *= pad_h

    # NMS
    dets = np.hstack([boxes, scores[:, np.newaxis]])
    keep = nms(dets, RETINAFACE_NMS_THRESH)
    boxes = boxes[keep]
    scores = scores[keep]
    landmarks = landmarks[keep]

    # Rescale from padded coords to original image coords
    results = []
    for i in range(len(boxes)):
        bbox = boxes[i] / scale_ratio
        kps = landmarks[i].reshape(5, 2) / scale_ratio
        results.append((bbox.astype(np.int32), kps.astype(np.float32), float(scores[i])))

    return results


# Image rotation, when necessary
def rotateImg(img, tiff_orient):
    if tiff_orient == 8 or tiff_orient == 5:
        img = np.rot90(img, 1)
    elif tiff_orient == 3 or tiff_orient == 4:
        img = np.rot90(img, 2)
    elif tiff_orient == 6 or tiff_orient == 7:
        img = np.rot90(img, 3)
    if tiff_orient == 5 or tiff_orient == 7:
        img = np.flipud(img)
    elif tiff_orient == 2 or tiff_orient == 4:
        img = np.fliplr(img)
    return img

# handles Palette images with Transparency expressed in bytes
def convertToRGB(image):
    if image.mode in ("L", "RGB", "P"):
        t = image.info.get("transparency")
        if isinstance(t, bytes):
            image = image.convert('RGBA')
    return image.convert('RGB')

def load_image(img_path, code):
    """Load image, convert to RGB numpy array and apply rotation."""
    tiff_orient = 1 if code == video else int(code)

    # The caller supplies the orientation for originals and 1 for an already
    # oriented preview. Ignore embedded EXIF so that it cannot rotate twice.
    img = cv2.imread(img_path, cv2.IMREAD_COLOR | cv2.IMREAD_IGNORE_ORIENTATION)
    if img is not None:
        img = cv2.cvtColor(img, cv2.COLOR_BGR2RGB)
    else:
        # PIL fallback for formats OpenCV can't handle
        with PIL.Image.open(img_path) as pil_img:
            try:
                pil_img.load()
            except OSError:
                # PNGs followed by other data, common among carved ones, fail after the image was already decoded
                if pil_img.tile:
                    raise
            img = np.array(convertToRGB(pil_img))

    return np.ascontiguousarray(rotateImg(img, tiff_orient))


def reduce_image(img, code, max_size):
    """Return the image limited to max_size, except video previews, and the applied scale."""
    h, w = img.shape[:2]
    if code == video or max(w, h) <= max_size:
        return img, 1
    scale = max_size / max(w, h)
    new_w, new_h = max(1, int(w * scale)), max(1, int(h * scale))
    return cv2.resize(img, (new_w, new_h), interpolation=cv2.INTER_LINEAR), scale


def load_and_preprocess(img_path, code, max_size):
    """Load image, convert to RGB numpy array, apply rotation and resizing."""
    return reduce_image(load_image(img_path, code), code, max_size)


def align_face_5pt(img_rgb, landmarks_5pt):
    """Align face to 112x112 using the similarity transform that best fits its 5 landmarks (least squares)."""
    src_mean, ref_mean = landmarks_5pt.mean(axis=0, dtype=np.float64), ARCFACE_REF.mean(axis=0, dtype=np.float64)
    src, ref = landmarks_5pt - src_mean, ARCFACE_REF - ref_mean
    norm = (src ** 2).sum()
    if norm < 1e-6:
        return None
    a = (src * ref).sum() / norm
    b = (src[:, 0] * ref[:, 1] - src[:, 1] * ref[:, 0]).sum() / norm
    scale = math.hypot(a, b)
    if scale < 1e-6:
        return None
    rotation = np.array([[a, -b], [b, a]])
    shift = ref_mean - rotation @ src_mean

    # Much larger faces are reduced in two steps, to avoid aliasing
    factor = min(8, max(1, int(1 / scale)))
    M = np.column_stack([rotation * factor, shift * factor + (factor - 1) / 2])
    face = cv2.warpAffine(img_rgb, M, (112 * factor, 112 * factor))
    return face if factor == 1 else cv2.resize(face, (112, 112), interpolation=cv2.INTER_AREA)


def get_auraface_embeddings_batch(session, input_name, aligned_faces_rgb):
    """Run AuraFace ONNX model on a batch of 112x112 aligned RGB faces.
    Returns list of L2-normalized embeddings."""
    if len(aligned_faces_rgb) == 0:
        return []

    batch = np.stack([
        ((face.astype(np.float32) - 127.5) / 127.5).transpose(2, 0, 1)
        for face in aligned_faces_rgb
    ])  # (N, 3, 112, 112)

    embeddings = session.run(None, {input_name: batch})[0]  # (N, 512)

    embeddings = np.asarray(embeddings, dtype=np.float32)
    if embeddings.shape != (len(aligned_faces_rgb), 512) or not np.isfinite(embeddings).all():
        raise ValueError('Recognition model must return one finite 512-dimensional embedding per face')
    norms = np.linalg.norm(embeddings, axis=1, keepdims=True)
    if not np.isfinite(norms).all() or np.any(norms <= 1e-10):
        raise ValueError('Recognition model returned an invalid embedding norm')
    embeddings = embeddings / norms
    return list(embeddings)


def write_response(locations, embeddings, detect_time):
    """Validate the complete response before writing any protocol bytes."""
    if len(locations) != len(embeddings):
        raise ValueError('Face locations and embeddings must have equal lengths')
    lines = [f'{len(locations)} {detect_time:.4f}']
    for location in locations:
        if len(location) != 4:
            raise ValueError('Face locations must contain four coordinates')
        # NumPy 2 scalar repr includes np.int32(...), which Java cannot parse.
        coordinates = tuple(int(value) for value in location)
        if coordinates[2] <= coordinates[0] or coordinates[1] <= coordinates[3]:
            raise ValueError('Face location must have positive width and height')
        lines.append(str(coordinates))
    for embedding in embeddings:
        vector = np.asarray(embedding, dtype=np.float32)
        if vector.shape != (512,) or not np.isfinite(vector).all():
            raise ValueError('Face embedding must contain 512 finite values')
        norm = float(np.linalg.norm(vector))
        if not math.isclose(norm, 1.0, rel_tol=1e-4, abs_tol=1e-4):
            raise ValueError('Face embedding must be L2-normalized')
        lines.append(' '.join(f'{float(value):.8g}' for value in vector))
    print('\n'.join(lines), file=stdout, flush=True)


def rescale_bbox(x1, y1, x2, y2, scale):
    """Rescale bounding box coordinates back to original image size."""
    return int(x1 / scale), int(y1 / scale), int(x2 / scale), int(y2 / scale)


def get_model(model, models_dest, providers):
    """Download a model on first use and return its path: the INT8 version, if there is one, when only the CPU is used."""
    if providers == ['CPUExecutionProvider']:
        model = INT8_MODELS.get(model[1], model)
    url, file, label = model
    return download_file(url, os.path.join(models_dest, file), label)


def process_one_image_auraface(img_path, code, det_session, det_input_name, det_size,
                               rec_session, rec_input_name, max_size, min_det_score, min_face_size=0):
    """Process one image using standalone RetinaFace detection + AuraFace recognition."""
    start = time.monotonic()
    try:
        original = load_image(img_path, code)
        img_rgb, scale = reduce_image(original, code, max_size)
    except Exception:
        print(imgError, file=stdout, flush=True)
        return

    img_bgr = img_rgb[:, :, ::-1]
    detect = detect_faces_retinaface
    if code == video:
        # The preview has many frames, so it can't be reduced to the size used for a single image
        if uses_gpu(det_session):
            detect = detect_faces_in_tiles
        else:
            det_size = max(det_size, *img_rgb.shape[:2])
    faces = detect(det_session, det_input_name, img_bgr, det_size, min_det_score)
    detect_time = time.monotonic() - start

    if not faces:
        write_response([], [], detect_time)
        return

    # Faces are taken from the original image, as small ones can't be recognized in the reduced image
    if max(original.shape) >= OPENCV_MAX_WARP_SIZE:
        original = img_rgb
    kps_scale = original.shape[1] / img_rgb.shape[1]

    aligned_faces = []
    locations = []
    for bbox, kps, score in faces:
        x1, y1, x2, y2 = bbox
        if scale != 1:
            x1, y1, x2, y2 = rescale_bbox(x1, y1, x2, y2, scale)
        if max(x2 - x1, y2 - y1) < min_face_size:
            continue
        aligned = align_face_5pt(original, kps * kps_scale)
        if aligned is None:
            continue
        aligned_faces.append(aligned)
        locations.append((y1, x2, y2, x1))

    if not aligned_faces:
        write_response([], [], detect_time)
        return

    embeddings = []
    batch_size = 1 if uses_gpu(rec_session) else RECOGNITION_BATCH_SIZE
    for i in range(0, len(aligned_faces), batch_size):
        embeddings += get_auraface_embeddings_batch(rec_session, rec_input_name, aligned_faces[i:i + batch_size])

    write_response(locations, embeddings, detect_time)


def process_one_image_insightface(img_path, code, app, max_size, min_det_score):
    """Process one image using InsightFace pipeline (buffalo_l/buffalo_s)."""
    start = time.monotonic()
    try:
        img_rgb, scale = load_and_preprocess(img_path, code, max_size)
    except Exception:
        print(imgError, file=stdout, flush=True)
        return

    img_bgr = img_rgb[:, :, ::-1]
    # A single call detects the faces and gets their features
    recognition = app.models['recognition'].session
    previous_time = recognition.run_time
    faces = app.get(img_bgr)
    detect_time = time.monotonic() - start - (recognition.run_time - previous_time)
    faces = [f for f in faces if f.det_score >= min_det_score]

    locations = []
    embeddings = []
    for face in faces:
        x1, y1, x2, y2 = face.bbox.astype(int)
        if scale != 1:
            x1, y1, x2, y2 = rescale_bbox(x1, y1, x2, y2, scale)
        location = (y1, x2, y2, x1)
        locations.append(location)
        embeddings.append(face.normed_embedding)
    write_response(locations, embeddings, detect_time)


def validate_options(max_size, model_name, det_size, min_det_score, execution_provider):
    if model_name not in SUPPORTED_MODELS:
        raise ValueError('Unsupported face model: ' + model_name)
    if max_size <= 0 or det_size <= 0:
        raise ValueError('maxResolution and detSize must be positive')
    if not math.isfinite(min_det_score) or not 0 <= min_det_score <= 1:
        raise ValueError('minDetScore must be finite and between 0 and 1')
    if execution_provider not in EXECUTION_PROVIDERS:
        raise ValueError('executionProvider must be auto, cpu or cuda')


def verify_session_provider(session, execution_provider, label):
    active = session.get_providers()
    print(f'{label} providers: {active}', file=sys.stderr, flush=True)
    if execution_provider == 'cuda':
        if 'CUDAExecutionProvider' not in active:
            raise RuntimeError(label + ': CUDA provider failed to load; check CUDA/cuDNN dependencies')
    elif execution_provider == 'cpu' and active != ['CPUExecutionProvider']:
        raise RuntimeError(label + ': explicit CPU mode loaded an unexpected provider')
    elif execution_provider == 'auto' and 'CUDAExecutionProvider' not in active:
        print(label + ': automatic CPU fallback is active.', file=sys.stderr, flush=True)
    # We control runtime fallback so it also retries the current image and keeps
    # the detector and recognizer on the same effective execution provider.
    session.disable_fallback()


ORT_RUNTIME_ERRORS = (ort_state.Fail, ort_state.RuntimeException, ort_state.EPFail)


class CudaInferenceError(RuntimeError):
    """An ORT execution failure from a session with an active CUDA provider."""


class GuardedSession:
    def __init__(self, session):
        self.session = session
        self.run_time = 0

    def __getattr__(self, name):
        return getattr(self.session, name)

    def run(self, *args, **kwargs):
        start = time.monotonic()
        try:
            return self.session.run(*args, **kwargs)
        except ORT_RUNTIME_ERRORS as error:
            if 'CUDAExecutionProvider' in self.session.get_providers():
                raise CudaInferenceError('CUDA inference failed: ' + str(error)) from error
            raise
        finally:
            self.run_time += time.monotonic() - start


def switch_sessions_to_cpu(sessions):
    for label, session in sessions:
        session.set_providers(['CPUExecutionProvider'])
        verify_session_provider(session, 'cpu', label)


class ProcessingPipeline:
    def __init__(self, process, sessions, execution_provider):
        self.process_image = process
        self.sessions = sessions
        self.execution_provider = execution_provider

    def process(self, img_path, code):
        try:
            self.process_image(img_path, code)
        except CudaInferenceError as error:
            if self.execution_provider != 'auto':
                raise RuntimeError(str(error) + '; explicit CUDA mode cannot fall back. '
                                   'Use executionProvider=cpu or fix the GPU environment.') from error
            print(warning + str(error) + '; switching this worker to CPU and retrying the image once.',
                  file=sys.stderr, flush=True)
            switch_sessions_to_cpu(self.sessions)
            # A retry failure propagates: it is a runtime failure, not an unreadable image.
            self.process_image(img_path, code)


def initialize_pipeline(factory, execution_provider, providers):
    """Create the complete pipeline, with one fresh CPU retry for auto CUDA failures."""
    try:
        process, sessions = factory(providers)
    except ORT_RUNTIME_ERRORS as error:
        if execution_provider != 'auto' or 'CUDAExecutionProvider' not in providers:
            raise
        print(warning + 'CUDA initialization failed: ' + str(error) + '; initializing both models on CPU.',
              file=sys.stderr, flush=True)
        process, sessions = factory(['CPUExecutionProvider'])
    for label, session in sessions:
        verify_session_provider(session, execution_provider, label)
    cuda_sessions = ['CUDAExecutionProvider' in session.get_providers() for _, session in sessions]
    if execution_provider == 'auto' and any(cuda_sessions) and not all(cuda_sessions):
        print(warning + 'Mixed CUDA/CPU initialization; switching both models to CPU.', file=sys.stderr, flush=True)
        switch_sessions_to_cpu(sessions)
    return ProcessingPipeline(process, sessions, execution_provider)


'''
Main function of external process which will detect and encode faces.
It is executed out of process to workaround python GIL bottleneck.
Multiprocessing module does not work with jep-3.9.1.
'''
def main():
    max_size = int(sys.argv[1])
    model_name = sys.argv[2]
    det_size = int(sys.argv[3])
    min_det_score = float(sys.argv[4])
    model_dir = sys.argv[5] if len(sys.argv) > 5 else None
    execution_provider = sys.argv[6] if len(sys.argv) > 6 else 'auto'
    detection_model = sys.argv[7] if len(sys.argv) > 7 else DEFAULT_DETECTION_MODEL
    min_face_size = int(sys.argv[8]) if len(sys.argv) > 8 else 0
    num_threads = int(sys.argv[9]) if len(sys.argv) > 9 else 2
    validate_options(max_size, model_name, det_size, min_det_score, execution_provider)
    if detection_model not in DETECTION_MODELS:
        raise ValueError('Unsupported detection model: ' + detection_model)
    preload_runtime_dlls(onnxruntime, execution_provider)
    providers = requested_providers(onnxruntime, execution_provider)

    use_auraface = (model_name == 'auraface')

    if use_auraface:
        # Standalone RetinaFace (MIT) + AuraFace recognition (Apache 2.0)
        models_dest = os.path.join(model_dir, 'models', AURAFACE_SUBDIR) if model_dir else '.'
        os.makedirs(models_dest, exist_ok=True)

        sess_opts = onnxruntime.SessionOptions()
        sess_opts.intra_op_num_threads = num_threads
        sess_opts.inter_op_num_threads = 1
        # The arena keeps the memory used by the largest input, without a gain in speed
        sess_opts.enable_cpu_mem_arena = False

        def factory(selected_providers):
            det_path = get_model(DETECTION_MODELS[detection_model], models_dest, selected_providers)
            rec_path = get_model((AURAFACE_REC_URL, AURAFACE_REC_FILE, 'AuraFace-v1 recognition model (~261 MB)'),
                                 models_dest, selected_providers)
            sys.stderr.write(f'Models: {os.path.basename(det_path)}, {os.path.basename(rec_path)}\n')
            det_session = GuardedSession(onnxruntime.InferenceSession(
                det_path, sess_options=sess_opts, providers=selected_providers,
                provider_options=session_provider_options(selected_providers)))
            rec_session = GuardedSession(onnxruntime.InferenceSession(
                rec_path, sess_options=sess_opts, providers=selected_providers,
                provider_options=session_provider_options(selected_providers)))
            det_input_name = det_session.get_inputs()[0].name
            rec_input_name = rec_session.get_inputs()[0].name

            def process_image(img_path, code):
                process_one_image_auraface(img_path, code, det_session, det_input_name, det_size,
                                           rec_session, rec_input_name, max_size, min_det_score, min_face_size)
            return process_image, [('RetinaFace', det_session), ('AuraFace', rec_session)]
    else:
        # InsightFace mode (buffalo_l, buffalo_s, etc.)
        from insightface.app import FaceAnalysis
        kwargs = {}
        if model_dir:
            kwargs['root'] = model_dir

        def factory(selected_providers):
            app = FaceAnalysis(name=model_name, providers=selected_providers,
                               provider_options=session_provider_options(selected_providers),
                               allowed_modules=['detection', 'recognition'], **kwargs)
            app.prepare(ctx_id=-1 if selected_providers == ['CPUExecutionProvider'] else 0,
                        det_size=(det_size, det_size))
            sessions = []
            for name, model in app.models.items():
                model.session = GuardedSession(model.session)
                sessions.append(('InsightFace ' + name, model.session))

            def process_image(img_path, code):
                process_one_image_insightface(img_path, code, app, max_size, min_det_score)
            return process_image, sessions

    pipeline = initialize_pipeline(factory, execution_provider, providers)
    if use_auraface:
        det_providers = pipeline.sessions[0][1].get_providers()
        rec_providers = pipeline.sessions[1][1].get_providers()
        sys.stderr.write(f'AuraFace mode: RetinaFace {detection_model} (MIT) + AuraFace (Apache 2.0)\n')
        sys.stderr.write(f'Providers: det={det_providers}, rec={rec_providers}\n')
    else:
        providers_used = [session.get_providers() for _, session in pipeline.sessions]
        sys.stderr.write(f'InsightFace mode: {model_name}\n')
        sys.stderr.write(f'InsightFace providers: {providers_used}\n')
    sys.stderr.flush()

    def process_safely(img_path, code):
        try:
            pipeline.process(img_path, code)
        except Exception as error:
            print('Face processing failed: ' + str(error), file=sys.stderr, flush=True)
            raise

    while True:
        global processed_files
        if processed_files >= max_files:
            break

        try:
            line = input()
        except EOFError:
            break
        if line == terminate:
            break
        if line == ping:
            print(ping, file=stdout, flush=True)
            continue

        if line.startswith('batch:'):
            n = int(line[6:])
            for _ in range(n):
                img_path = input()
                code = input()
                process_safely(img_path, code)
                processed_files += 1
            continue

        processed_files += 1
        code = input()
        process_safely(line, code)

    return

def run_worker():
    try:
        main()
    except Exception:
        import traceback
        try:
            traceback.print_exc(file=sys.stderr)
            sys.stderr.flush()
        finally:
            # A failed CUDA context can also hang during interpreter cleanup.
            # Exit immediately so the task observes EOF and discards this worker.
            os._exit(1)
    # Force exit to avoid ONNX Runtime GPU session hanging on cleanup.
    os._exit(0)


if __name__ == "__main__":
    run_worker()

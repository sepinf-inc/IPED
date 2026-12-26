"""Worker protocol, provider selection, image orientation and model downloads."""
import ast
import contextlib
import hashlib
import io
import pathlib
import sys
import tempfile
import threading
import unittest
from concurrent.futures import ThreadPoolExecutor
from types import SimpleNamespace
from unittest.mock import Mock, patch

sys.path.insert(0, str(pathlib.Path(__file__).resolve().parents[3] / 'resources/scripts/tasks'))
import FaceRecognitionModelConfig as models
import FaceRecognitionProcess as worker
import numpy as np
from PIL import Image


def mock_session(provider='CPUExecutionProvider'):
    session = Mock()
    session.get_providers.return_value = [provider]
    return session


class WorkerTests(unittest.TestCase):
    def test_explicit_cpu_never_requests_cuda(self):
        runtime = SimpleNamespace(get_available_providers=lambda: ['CUDAExecutionProvider', 'CPUExecutionProvider'])
        self.assertEqual(worker.requested_providers(runtime, 'cpu'), ['CPUExecutionProvider'])

    def test_cuda_is_requested_only_if_there_is_a_gpu_and_its_libraries(self):
        runtime = Mock()
        runtime.get_available_providers.return_value = ['CUDAExecutionProvider', 'CPUExecutionProvider']
        for memory, loaded, available in ((2048, 'CUDAExecutionProvider', True), (0, 'CUDAExecutionProvider', False),
                                          (2048, 'CPUExecutionProvider', False)):
            runtime.InferenceSession.return_value = mock_session(loaded)
            with self.subTest(memory=memory, loaded=loaded), \
                    patch.object(worker, 'get_gpu_memory', return_value=memory):
                if available:
                    for provider in ('auto', 'cuda'):
                        self.assertEqual(worker.requested_providers(runtime, provider)[0], 'CUDAExecutionProvider')
                else:
                    self.assertEqual(worker.requested_providers(runtime, 'auto'), ['CPUExecutionProvider'])
                    with self.assertRaises(RuntimeError):
                        worker.requested_providers(runtime, 'cuda')

    def test_model_used_to_check_cuda_is_valid(self):
        session = worker.onnxruntime.InferenceSession(worker.TEST_MODEL, providers=['CPUExecutionProvider'])
        self.assertEqual(session.run(None, {'x': np.float32([3])})[0].tolist(), [3])

    def test_cuda_requires_available_and_loaded_provider(self):
        with self.assertRaises(RuntimeError):
            worker.requested_providers(SimpleNamespace(get_available_providers=lambda: ['CPUExecutionProvider']), 'cuda')
        session = Mock()
        session.get_providers.return_value = ['CPUExecutionProvider']
        with self.assertRaises(RuntimeError):
            worker.verify_session_provider(session, 'cuda', 'recognition')
        session.get_providers.return_value = ['CUDAExecutionProvider', 'CPUExecutionProvider']
        worker.verify_session_provider(session, 'cuda', 'recognition')
        session.disable_fallback.assert_called_once_with()

    def test_preload_diagnostics_do_not_use_protocol_stdout(self):
        runtime = SimpleNamespace(preload_dlls=lambda: print('DLL warning'))
        output, errors = io.StringIO(), io.StringIO()
        with contextlib.redirect_stdout(output), contextlib.redirect_stderr(errors):
            worker.preload_runtime_dlls(runtime, 'auto')
        self.assertEqual(output.getvalue(), '')
        self.assertIn('DLL warning', errors.getvalue())

    def test_cpu_does_not_preload_or_change_dll_search_paths(self):
        runtime = Mock()
        with patch.object(worker, 'expose_nvidia_dll_directories') as expose:
            worker.preload_runtime_dlls(runtime, 'cpu')
        expose.assert_not_called()
        runtime.preload_dlls.assert_not_called()

    def test_input_size_is_fixed_on_gpu_only(self):
        for provider, shape in (('CUDAExecutionProvider', (1, 3, 640, 640)), ('CPUExecutionProvider', (1, 3, 320, 640))):
            session = mock_session(provider)
            session.run.side_effect = StopIteration
            with self.subTest(provider=provider), self.assertRaises(StopIteration):
                worker.detect_faces_retinaface(session, 'input', np.zeros((300, 640, 3), np.uint8), 640, .5)
            self.assertEqual(session.run.call_args.args[1]['input'].shape, shape)

    def test_detection_in_tiles_finds_each_face_once(self):
        # Each face is a rectangle of a single color. Return the visible part of them, as the detector does.
        faces = {10: (5, 5, 45, 45), 20: (300, 310, 350, 360), 30: (900, 1500, 960, 1560), 40: (100, 700, 600, 1300)}
        image = np.zeros((1600, 1000, 3), np.uint8)
        for color, (x1, y1, x2, y2) in faces.items():
            image[y1:y2, x1:x2] = color

        def detect(session, input_name, img, det_size, score_thresh):
            found = []
            for color in faces:
                y, x = np.nonzero(img[:, :, 0] == color)
                if len(x):
                    box = np.array([x.min(), y.min(), x.max() + 1, y.max() + 1])
                    found.append((box, np.array([box[:2]] * 5), .9))
            return found

        with patch.object(worker, 'detect_faces_retinaface', detect):
            found = worker.detect_faces_in_tiles(None, 'input', image, 640, .5)
        self.assertEqual(sorted(tuple(int(v) for v in box) for box, _, _ in found), sorted(faces.values()))
        for box, kps, _ in found:
            self.assertEqual(kps.tolist(), [box[:2].tolist()] * 5)

    def test_invalid_options(self):
        for options in [(0, 'auraface', 640, .5, 'cpu'), (1024, 'typo', 640, .5, 'cpu'),
                        (1024, 'auraface', -1, .5, 'cpu'), (1024, 'auraface', 640, float('nan'), 'cpu'),
                        (1024, 'auraface', 640, 1.1, 'cpu'), (1024, 'auraface', 640, .5, 'typo')]:
            with self.subTest(options=options), self.assertRaises(ValueError):
                worker.validate_options(*options)

    def test_response_has_plain_integer_coordinates_and_complete_embeddings(self):
        output = io.StringIO()
        vector = np.zeros(512, dtype=np.float32)
        vector[0] = 1
        with patch.object(worker, 'stdout', output):
            worker.write_response([(np.int32(1), np.int64(4), np.int32(3), np.int64(2))], [vector], 0.25)
        lines = output.getvalue().splitlines()
        self.assertEqual(lines[0], '1 0.2500')
        self.assertEqual(ast.literal_eval(lines[1]), (1, 4, 3, 2))
        self.assertEqual(len(lines[2].split()), 512)

    def test_invalid_embedding_never_writes_partial_response(self):
        for vector in (np.zeros(512), np.ones(128), np.full(512, np.nan), np.ones(512)):
            output = io.StringIO()
            with patch.object(worker, 'stdout', output), self.assertRaises(ValueError):
                worker.write_response([(1, 4, 3, 2)], [vector], 0)
            self.assertEqual(output.getvalue(), '')

    def test_degenerate_boxes_never_write_partial_response(self):
        vector = np.zeros(512, dtype=np.float32)
        vector[0] = 1
        for location in [(1, 2, 3, 4), (1, 4, 1, 2), (1, 2, 3, 2)]:
            output = io.StringIO()
            with patch.object(worker, 'stdout', output), self.assertRaises(ValueError):
                worker.write_response([location], [vector], 0)
            self.assertEqual(output.getvalue(), '')

    def test_recognition_rejects_zero_nan_wrong_dimension_and_count(self):
        session = Mock()
        face = np.zeros((112, 112, 3), dtype=np.uint8)
        for result in (np.zeros((1, 512)), np.full((1, 512), np.nan), np.ones((1, 128)), np.ones((2, 512))):
            session.run.return_value = [result]
            with self.assertRaises(ValueError):
                worker.get_auraface_embeddings_batch(session, 'input', [face])

    def test_detection_input_is_not_square_nor_enlarged_too_much(self):
        for (height, width), expected in [((768, 1024), (480, 640)), ((1024, 300), (640, 192)),
                                          ((100, 60), (224, 128)), ((640, 640), (640, 640))]:
            session = mock_session()
            anchors = len(worker.generate_prior_boxes(*expected))
            conf = np.zeros((1, anchors, 2), dtype=np.float32)
            conf[0, 0, 1] = 0.9
            session.run.return_value = [np.zeros((1, anchors, 4)), conf, np.zeros((1, anchors, 10))]
            image = np.zeros((height, width, 3), dtype=np.uint8)
            faces = worker.detect_faces_retinaface(session, 'input', image, 640, 0.5)
            self.assertEqual(session.run.call_args[0][1]['input'].shape, (1, 3) + expected)
            # The first anchor is centered at (4, 4) in the input
            scale = min(640 / width, 640 / height, 2)
            self.assertEqual(len(faces), 1)
            np.testing.assert_allclose(faces[0][1], np.full((5, 2), 4 / scale), rtol=1e-5)

    def test_alignment_fits_landmarks_of_any_size_and_rotation(self):
        center = worker.ARCFACE_REF.mean(axis=0)
        for size in (0.2, 1, 3.7, 20):
            for angle in (0, 35, 90, 180):
                rad = np.radians(angle)
                turn = size * np.array([[np.cos(rad), -np.sin(rad)], [np.sin(rad), np.cos(rad)]])
                points = ((worker.ARCFACE_REF - center) @ turn.T + 1500).astype(np.float32)
                # A gradient in the direction of the eyes must be horizontal in the aligned face
                y, x = np.mgrid[0:3000, 0:3000].astype(np.float32)
                along = ((x - 1500) * turn[0, 0] + (y - 1500) * turn[1, 0]) / size ** 2
                aligned = worker.align_face_5pt(along, points)
                self.assertEqual(aligned.shape, (112, 112))
                np.testing.assert_allclose(aligned[60], np.arange(112) - center[0], atol=0.2)
        self.assertIsNone(worker.align_face_5pt(np.zeros((9, 9, 3), np.uint8), np.ones((5, 2), np.float32)))

    def test_faces_are_taken_from_the_original_image(self):
        kps = worker.ARCFACE_REF / 10
        with patch.object(worker, 'detect_faces_retinaface', return_value=[((1, 2, 11, 14), kps, 0.9)]), \
                patch.object(worker, 'align_face_5pt', return_value=None) as align, \
                patch.object(worker, 'write_response'), tempfile.TemporaryDirectory() as directory:
            path = str(pathlib.Path(directory) / 'large.png')
            Image.new('RGB', (1000, 600)).save(path)
            worker.process_one_image_auraface(path, '1', None, 'input', 640, None, 'input', 100, 0.5)
        self.assertEqual(align.call_args[0][0].shape, (600, 1000, 3))
        np.testing.assert_allclose(align.call_args[0][1], kps * 10, rtol=1e-5)

    def test_faces_too_small_in_the_original_image_are_ignored(self):
        faces = [((0, 0, w, h), worker.ARCFACE_REF, 0.9) for w, h in ((3, 3), (3, 4), (20, 20))]
        with patch.object(worker, 'detect_faces_retinaface', return_value=faces), \
                patch.object(worker, 'get_auraface_embeddings_batch', side_effect=lambda s, i, f: f), \
                patch.object(worker, 'write_response') as write, tempfile.TemporaryDirectory() as directory:
            path = str(pathlib.Path(directory) / 'image.png')
            Image.new('RGB', (400, 400)).save(path)
            for max_size, expected in ((400, 1), (100, 2)):
                worker.process_one_image_auraface(path, '1', mock_session(), 'input', 640, mock_session(), 'input',
                                                  max_size, 0.5, 16)
                self.assertEqual(len(write.call_args[0][0]), expected)

    def test_detection_time_does_not_include_the_features(self):
        clock = [0]

        def spend(seconds, result=None):
            clock[0] += seconds
            return result

        recognition = worker.GuardedSession(Mock(run=lambda *args: spend(5)))
        app = Mock(models={'recognition': SimpleNamespace(session=recognition)})
        app.get = lambda image: spend(2, [recognition.run(None, {}) for _ in range(3)] and [])
        faces = [((0, 0, 20, 20), worker.ARCFACE_REF, 0.9)]
        with patch.object(worker, 'time', Mock(monotonic=lambda: clock[0])), \
                patch.object(worker, 'detect_faces_retinaface', side_effect=lambda *args: spend(3, faces)), \
                patch.object(worker, 'get_auraface_embeddings_batch', side_effect=lambda s, i, f: spend(7, f)), \
                patch.object(worker, 'write_response') as write, tempfile.TemporaryDirectory() as directory:
            path = str(pathlib.Path(directory) / 'image.png')
            Image.new('RGB', (400, 400)).save(path)
            worker.process_one_image_auraface(path, '1', mock_session(), 'input', 640, mock_session(), 'input',
                                              400, 0.5)
            self.assertEqual(write.call_args[0][2], 3)
            for _ in range(2):
                worker.process_one_image_insightface(path, '1', app, 400, 0.5)
                self.assertEqual(write.call_args[0][2], 2)

    def test_video_preview_is_not_reduced(self):
        with patch.object(worker, 'detect_faces_retinaface', return_value=[]) as detect, \
                patch.object(worker, 'detect_faces_in_tiles', return_value=[]) as detect_in_tiles, \
                patch.object(worker, 'write_response'), tempfile.TemporaryDirectory() as directory:
            path = str(pathlib.Path(directory) / 'preview.png')
            Image.new('RGB', (1300, 900)).save(path)
            for code, det_size in ((worker.video, 1300), ('1', 640)):
                worker.process_one_image_auraface(path, code, mock_session(), 'input', 640, mock_session(), 'input',
                                                  1024, 0.5)
                self.assertEqual(detect.call_args[0][3], det_size)
            detect_in_tiles.assert_not_called()
            gpu_session = mock_session('CUDAExecutionProvider')
            worker.process_one_image_auraface(path, worker.video, gpu_session, 'input', 640, gpu_session, 'input',
                                              1024, 0.5)
            self.assertEqual(detect_in_tiles.call_args[0][2].shape, (900, 1300, 3))
            self.assertEqual(detect_in_tiles.call_args[0][3], 640)

    def test_all_passed_orientations_match_pillow_on_both_loaders(self):
        pixels = np.arange(3 * 5 * 3, dtype=np.uint8).reshape((3, 5, 3))
        transposes = [None, Image.Transpose.FLIP_LEFT_RIGHT, Image.Transpose.ROTATE_180,
                      Image.Transpose.FLIP_TOP_BOTTOM, Image.Transpose.TRANSPOSE,
                      Image.Transpose.ROTATE_270, Image.Transpose.TRANSVERSE, Image.Transpose.ROTATE_90]
        with tempfile.TemporaryDirectory() as directory:
            path = pathlib.Path(directory) / 'oriented.png'
            image = Image.fromarray(pixels)
            exif = image.getexif()
            exif[274] = 6  # The explicitly passed orientation takes precedence.
            image.save(path, exif=exif)
            for orientation, transpose in enumerate(transposes, 1):
                expected = np.array(image if transpose is None else image.transpose(transpose))
                with self.subTest(orientation=orientation):
                    actual, scale = worker.load_and_preprocess(str(path), str(orientation), 1024)
                    np.testing.assert_array_equal(actual, expected)
                    self.assertEqual(scale, 1)
                    self.assertTrue(actual.flags.c_contiguous)
                    with patch.object(worker.cv2, 'imread', return_value=None):
                        fallback, _ = worker.load_and_preprocess(str(path), str(orientation), 1024)
                    np.testing.assert_array_equal(fallback, expected)


    def test_png_followed_by_other_data_is_loaded(self):
        image = np.random.default_rng(1).integers(0, 256, (40, 60, 3), dtype=np.uint8)
        encoded = io.BytesIO()
        Image.fromarray(image).save(encoded, 'PNG')
        withoutEnd = encoded.getvalue()[:-12]
        with tempfile.TemporaryDirectory() as directory:
            path = pathlib.Path(directory) / 'carved.png'
            path.write_bytes(withoutEnd + b'other data ' * 100)
            np.testing.assert_array_equal(worker.load_image(str(path), '1'), image)
            # The image data was not found
            path.write_bytes(withoutEnd[:33] + b'other data ' * 100)
            with self.assertRaises(OSError):
                worker.load_image(str(path), '1')


class DownloadTests(unittest.TestCase):
    payload = b'verified model bytes'

    def download(self, path):
        return models.download_file('https://example.invalid/model', str(path),
                                    expected_size=len(self.payload),
                                    expected_sha256=hashlib.sha256(self.payload).hexdigest())

    def retrieve(self, url, path):
        pathlib.Path(path).write_bytes(self.payload)

    def test_valid_cache_is_reused_and_corrupt_cache_replaced(self):
        with tempfile.TemporaryDirectory() as directory:
            path = pathlib.Path(directory) / 'model.onnx'
            path.write_bytes(b'corrupt')
            with patch('urllib.request.urlretrieve', side_effect=self.retrieve) as retrieve:
                self.download(path)
                self.download(path)
            retrieve.assert_called_once()
            self.assertEqual(path.read_bytes(), self.payload)

    def test_certificate_is_verified_accepting_any_trusted_certificate_of_the_chain(self):
        import ssl
        import urllib.request
        contexts = []

        def retrieve(url, path):
            contexts.extend(handler._context for handler in urllib.request._opener.handlers
                            if isinstance(handler, urllib.request.HTTPSHandler))
            self.retrieve(url, path)

        with tempfile.TemporaryDirectory() as directory, patch('urllib.request._opener', None), \
                patch('urllib.request.urlretrieve', side_effect=retrieve):
            self.download(pathlib.Path(directory) / 'model.onnx')
        self.assertEqual(len(contexts), 1)
        self.assertEqual(contexts[0].verify_mode, ssl.CERT_REQUIRED)
        self.assertTrue(contexts[0].check_hostname)
        self.assertTrue(contexts[0].verify_flags & 0x80000)

    def test_interruption_and_bad_bytes_do_not_publish_partial_model(self):
        for failure in ('interrupt', 'bad_bytes'):
            with tempfile.TemporaryDirectory() as directory:
                path = pathlib.Path(directory) / 'model.onnx'
                def retrieve(url, temporary):
                    pathlib.Path(temporary).write_bytes(b'partial')
                    if failure == 'interrupt':
                        raise OSError('connection lost')
                with patch('urllib.request.urlretrieve', side_effect=retrieve), self.assertRaises((ValueError, OSError)):
                    self.download(path)
                self.assertFalse(path.exists())
                self.assertEqual(list(path.parent.iterdir()), [])

    def test_permission_error_is_propagated_and_temporary_removed(self):
        with tempfile.TemporaryDirectory() as directory:
            path = pathlib.Path(directory) / 'model.onnx'
            with patch('urllib.request.urlretrieve', side_effect=self.retrieve), patch('os.replace', side_effect=PermissionError('denied')):
                with self.assertRaises(PermissionError):
                    self.download(path)
            self.assertEqual(list(path.parent.iterdir()), [])

    def test_concurrent_verified_winner_survives_windows_sharing_violation(self):
        with tempfile.TemporaryDirectory() as directory:
            path = pathlib.Path(directory) / 'model.onnx'
            def publish_winner_then_deny_replace(temporary, destination):
                pathlib.Path(destination).write_bytes(self.payload)
                raise PermissionError('Windows reader denies delete sharing')
            with patch('urllib.request.urlretrieve', side_effect=self.retrieve), \
                    patch('os.replace', side_effect=publish_winner_then_deny_replace):
                self.assertEqual(self.download(path), str(path))
            self.assertEqual(path.read_bytes(), self.payload)
            self.assertEqual(list(path.parent.iterdir()), [path])

    def test_permission_error_with_corrupt_target_still_propagates(self):
        with tempfile.TemporaryDirectory() as directory:
            path = pathlib.Path(directory) / 'model.onnx'
            path.write_bytes(b'corrupt')
            with patch('urllib.request.urlretrieve', side_effect=self.retrieve), \
                    patch('os.replace', side_effect=PermissionError('denied')):
                with self.assertRaises(PermissionError):
                    self.download(path)
            self.assertEqual(path.read_bytes(), b'corrupt')
            self.assertEqual(list(path.parent.iterdir()), [path])

    def test_parallel_downloads_publish_only_verified_bytes(self):
        barrier = threading.Barrier(2)
        with tempfile.TemporaryDirectory() as directory:
            path = pathlib.Path(directory) / 'model.onnx'
            def retrieve(url, temporary):
                self.retrieve(url, temporary)
                barrier.wait(timeout=5)
            with patch('urllib.request.urlretrieve', side_effect=retrieve), ThreadPoolExecutor(max_workers=2) as pool:
                results = list(pool.map(lambda _: self.download(path), range(2)))
            self.assertEqual(results, [str(path), str(path)])
            self.assertEqual(path.read_bytes(), self.payload)
            self.assertEqual(list(path.parent.iterdir()), [path])


if __name__ == '__main__':
    unittest.main()

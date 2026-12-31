"""Subprocess protocol and shared Jep-task lifecycle tests without a JVM."""
import importlib.util
import io
import subprocess
import sys
import types
from pathlib import Path
from unittest.mock import Mock

import pytest


@pytest.fixture
def task_module(monkeypatch):
    java_lang = types.ModuleType('java.lang')
    java_lang.System = types.SimpleNamespace(getProperty=lambda name: 'test-iped')
    config_module = types.ModuleType('iped.engine.config')
    config_module.VideoThumbsConfig = object()
    properties = types.ModuleType('iped.properties')
    properties.ExtraProperties = types.SimpleNamespace(
        FACE_COUNT='face_count', FACE_MODEL='face_model', FACE_LOCATIONS='face_locations',
        FACE_ENCODINGS='face_encodings', IMAGE_META_PREFIX='image:',
        HASHDB_STATUS='hashDb:status')
    monkeypatch.setitem(sys.modules, 'java.lang', java_lang)
    monkeypatch.setitem(sys.modules, 'iped.engine.config', config_module)
    monkeypatch.setitem(sys.modules, 'iped.properties', properties)
    path = Path(__file__).resolve().parents[3] / 'resources/scripts/tasks/FaceRecognitionTask.py'
    spec = importlib.util.spec_from_file_location('face_task_under_test', path)
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    module.logger = Mock()
    module.numThreads = 8
    module.javaConverter = types.SimpleNamespace(toKnnVector=lambda values: values)
    monkeypatch.setattr(module, 'checkDependencies', Mock(return_value=0))
    module.originalCreateExternalProcess = module.createExternalProcess
    monkeypatch.setattr(module, 'createExternalProcess', Mock(side_effect=lambda: Worker()))
    return module


def init_without_workers(module, task, config):
    """Initialize a task and remove its first worker, for tests that use their own workers."""
    task.init(config)
    module.processQueue.get_nowait()
    module.numCreatedProcs = 0


def configuration(values=None, enabled=True):
    props = types.SimpleNamespace(getProperty=(values or {}).get)
    task = types.SimpleNamespace(isEnabled=lambda: enabled, getConfiguration=lambda: props)
    return types.SimpleNamespace(
        getTaskConfigurable=lambda name: task,
        findObject=lambda kind: types.SimpleNamespace(getVideoThumbsSubitems=lambda: False))


class Worker:
    def __init__(self, response=''):
        self.stdin = io.StringIO()
        self.stdout = io.StringIO(response)
        self.stderr = io.StringIO()
        self.pid = 1
        self.showMessages = False
        self.lastMessages = []
        self.stderrThread = Mock()
        self.status = None
        self.killed = False
        self.waited = False

    def poll(self):
        return self.status

    def kill(self):
        self.killed = True
        self.status = -9

    def wait(self, timeout=None):
        self.waited = True
        self.status = 0 if self.status is None else self.status
        return self.status


class Item:
    def __init__(self, hash_value='image'):
        self.attributes = {'hasThumb': True}
        self.hash = hash_value

    def getHash(self):
        return self.hash

    def getExtraAttribute(self, name):
        return self.attributes.get(name)

    def setExtraAttribute(self, name, value):
        self.attributes[name] = value

    def getMetadata(self):
        return {'image:Width': '100', 'image:Height': '100', 'image:tiff:Orientation': '1'}

    def getMediaType(self):
        return types.SimpleNamespace(toString=lambda: 'image/jpeg')

    def getViewFile(self):
        return None

    def hasPreview(self):
        return False

    def getTempFile(self):
        return types.SimpleNamespace(getAbsolutePath=lambda: 'image.jpg')

    def getPath(self):
        return 'image.jpg'


def worker_task(module):
    """Create a task of a processing worker, as PythonTask.java does. There are no workers in the interface."""
    task = module.FaceRecognitionTask()
    task.worker = object()
    return task


def embedding(first='1', rest='0', size=512):
    return ' '.join([first] + [rest] * (size - 1)) + '\n'


def test_last_initialized_instance_drains_every_worker_and_resets(task_module):
    module = task_module
    tasks = [module.FaceRecognitionTask() for _ in range(3)]
    for task in tasks:
        task.init(configuration({'maxResolution': '2048', 'insightFaceModel': 'buffalo_s'}))
    module.processQueue.get_nowait()
    assert module.checkDependencies.call_count == 1
    workers = [Worker(), Worker(), Worker()]
    for worker in workers:
        module.processQueue.put(worker)
    module.numCreatedProcs = 3
    tasks[0].finish()
    tasks[0].finish()  # Idempotent even when a framework calls finish twice.
    tasks[1].finish()
    assert not any(worker.waited for worker in workers)
    tasks[2].finish()
    assert all(worker.waited and worker.stdout.closed for worker in workers)
    assert module.processQueue is None and module.numCreatedProcs == 0
    assert module.FaceRecognitionTask.enabled is None
    gui_task = module.FaceRecognitionTask()
    init_without_workers(module, gui_task, configuration({'numFaceRecognitionProcesses': '1'}))
    assert module.max_size == 1024 and module.model_name == 'auraface'
    assert module.checkDependencies.call_count == 2
    worker = Worker()
    module.processQueue.put(worker)
    module.numCreatedProcs = 1
    gui_task.finish()
    assert worker.waited and module.activeInstances == 0


@pytest.mark.parametrize('threads,gpu_memory,value,processes,threads_per_process', [
    (48, 0, None, 24, 1), (8, 0, None, 4, 1), (1, 0, None, 1, 1), (8, 0, '2', 2, 2), (48, 0, '1', 1, 4),
    (48, 1024, None, 1, 4), (48, 2048, None, 1, 4), (48, 4095, None, 2, 4), (48, 24564, None, 4, 4),
    (4, 24564, None, 2, 1), (48, 2048, '3', 3, 4),
])
def test_default_processes_and_threads(task_module, threads, gpu_memory, value, processes, threads_per_process):
    task_module.numThreads = threads
    task_module.checkDependencies.return_value = gpu_memory
    task = task_module.FaceRecognitionTask()
    task.init(configuration({'numFaceRecognitionProcesses': value}))
    assert task_module.maxProcesses == task_module.processQueue.maxsize == processes
    assert task_module.threadsPerProcess == threads_per_process
    task.finish()


@pytest.mark.parametrize('values', [
    {'numFaceRecognitionProcesses': '0'}, {'numFaceRecognitionProcesses': '-1'},
    {'insightFaceModel': 'unknown'}, {'executionProvider': 'gpu'},
    {'minDetScore': 'nan'}, {'minDetScore': '1.1'}, {'detSize': '0'},
])
def test_invalid_configuration_fails_before_dependencies(task_module, values):
    with pytest.raises(ValueError):
        task_module.FaceRecognitionTask().init(configuration(values))
    task_module.checkDependencies.assert_not_called()


@pytest.mark.parametrize('response', [
    '', '0\n', '-1 0\n', '100001 0\n', 'not-a-count 0\n', '0 not-a-time\n',
    '1 0\n(1, 2, 3)\n', '1 0\n(3, 2, 1, 0)\n',
    '1 0\n(0, 2, 2, 0)\n' + embedding(size=128),
    '1 0\n(0, 2, 2, 0)\n' + embedding(first='nan'),
    '1 0\n(0, 2, 2, 0)\n' + embedding(first='inf'),
    '1 0\n(0, 2, 2, 0)\n' + embedding(first='0'),
    '1 0\n(0, 2, 2, 0)\n' + embedding(first='2'),
])
def test_bad_protocol_discards_worker_and_next_item_recovers(task_module, monkeypatch, response):
    module = task_module
    task = module.FaceRecognitionTask()
    init_without_workers(module, task, configuration({'numFaceRecognitionProcesses': '1'}))
    broken, healthy = Worker('ping\n' + response), Worker('ping\n0 0\n')
    monkeypatch.setattr(module, 'createExternalProcess', Mock(side_effect=[broken, healthy]))
    failed = Item('bad')
    task.process(failed)
    assert 'face_count' not in failed.attributes and 'bad_count' not in module.cache
    assert broken.killed and broken.waited and module.numCreatedProcs == 0
    assert module.processQueue.empty()
    successful = Item('good')
    task.process(successful)
    assert successful.attributes['face_count'] == 0
    assert successful.attributes['face_model'] == 'auraface'
    assert module.numCreatedProcs == 1 and module.processQueue.qsize() == 1
    task.finish()


def test_all_finished_workers_in_the_queue_are_replaced(task_module, monkeypatch, capfd):
    module = task_module
    task = module.FaceRecognitionTask()
    init_without_workers(module, task, configuration({'numFaceRecognitionProcesses': '3'}))
    finished, healthy = [Worker() for _ in range(3)], Worker('ping\n0 0\n')
    finished[0].stdin = Mock(write=Mock(side_effect=OSError(22, 'Invalid argument')))
    for worker in finished:
        module.processQueue.put(worker)
    module.numCreatedProcs = 3
    monkeypatch.setattr(module, 'createExternalProcess', Mock(return_value=healthy))
    item = Item()
    task.process(item)
    assert item.attributes['face_count'] == 0
    assert module.itemStats['Images'] == {module.SUCCESS: 1}
    assert all(worker.waited for worker in finished)
    assert module.numCreatedProcs == 1 and module.processQueue.qsize() == 1
    # This is normal, so it must not look like an error in the log
    assert capfd.readouterr().err == ''
    task.finish()


def test_valid_embeddings_and_cached_results_keep_model_tag(task_module, monkeypatch):
    module = task_module
    task = module.FaceRecognitionTask()
    init_without_workers(module, task, configuration())
    worker = Worker('ping\n1 0\n(0, 10, 10, 0)\n' + embedding())
    monkeypatch.setattr(module, 'createExternalProcess', Mock(return_value=worker))
    original, duplicate = Item(), Item()
    task.process(original)
    task.process(duplicate)
    assert original.attributes == duplicate.attributes
    assert original.attributes['face_model'] == 'auraface'
    assert original.attributes['face_locations'] == [[0, 10, 10, 0]]
    assert len(original.attributes['face_encodings'][0]) == 512
    assert module.createExternalProcess.call_count == 1
    task.finish()


def test_image_load_error_keeps_worker_and_caches_failure(task_module, monkeypatch):
    module = task_module
    task = module.FaceRecognitionTask()
    init_without_workers(module, task, configuration())
    worker = Worker('ping\nimage_error\n')
    monkeypatch.setattr(module, 'createExternalProcess', Mock(return_value=worker))
    item = Item()
    task.process(item)
    assert 'face_count' not in item.attributes
    assert module.cache['image_count'] == -1
    assert not worker.killed and module.processQueue.qsize() == 1
    task.finish()


@pytest.mark.parametrize('first, line, level', [
    (True, 'Downloading model', 'info'), (False, 'Downloading model', 'debug'),
    (True, 'WARNING: CUDA inference failed', 'warn'), (False, 'WARNING: CUDA inference failed', 'warn')])
@pytest.mark.parametrize('prefix', ['', '\0', '\0\x1b\0[\0m\0'])
def test_level_of_the_subprocess_messages(task_module, first, line, level, prefix):
    module = task_module
    worker = Worker()
    worker.showMessages = first
    worker.stderr = io.StringIO('\n' + prefix + line + '\n')
    module.log_stderr(worker)
    assert [call[0] for call in module.logger.method_calls] == [level]
    assert worker.lastMessages == [line] and worker.stderr.closed


def test_messages_of_an_image_are_shown_only_if_it_fails(task_module, monkeypatch):
    module = task_module
    task = module.FaceRecognitionTask()
    init_without_workers(module, task, configuration({'numFaceRecognitionProcesses': '1'}))
    worker = Worker('ping\nimage_error\nping\n')
    worker.showMessages = True
    worker.lastMessages = ['message of the start']
    # The messages of the last image are available when the thread that reads them finishes
    worker.stderrThread.join.side_effect = lambda timeout: worker.lastMessages.append('Face processing failed')
    monkeypatch.setattr(module, 'createExternalProcess', Mock(return_value=worker))
    module.logger.reset_mock()
    task.process(Item('not-loaded'))
    assert not worker.showMessages
    assert [call[0] for call in module.logger.method_calls] == ['debug']
    task.process(Item('failed'))
    message = module.logger.error.call_args.args[0]
    assert message.endswith('The subprocess finished without a response | Face processing failed')
    task.finish()


def test_statistics_are_logged_once_and_cleared(task_module, monkeypatch):
    module = task_module
    task = module.FaceRecognitionTask()
    init_without_workers(module, task, configuration({'numFaceRecognitionProcesses': '1'}))
    counts = (0, 0, 1, 2, 3, 10, 11, 40)
    responses = ''.join('ping\n%d 0\n' % n + '(0, 10, 10, 0)\n' * n + embedding() * n for n in counts)
    healthy, broken = Worker(responses + 'ping\nimage_error\n'), Worker('ping\n-1 0\n')
    monkeypatch.setattr(module, 'createExternalProcess', Mock(return_value=healthy))
    for i in range(len(counts) + 1):
        task.process(Item('image%d' % i))
    task.process(Item('image0'))
    module.processQueue.get_nowait()
    module.processQueue.put(broken)
    task.process(Item('broken'))

    small, no_thumb, no_hash, done = Item('small'), Item('no-thumb'), Item(None), Item('done')
    small.getMetadata = lambda: {'image:Width': '10', 'image:Height': '100'}
    no_thumb.attributes['hasThumb'] = False
    done.attributes['face_count'] = 1
    text, unknown, video = Item('text'), Item('unknown'), Item('video')
    text.getMediaType = lambda: types.SimpleNamespace(toString=lambda: 'text/plain')
    unknown.getMediaType = lambda: None
    video.getMediaType = lambda: types.SimpleNamespace(toString=lambda: 'video/mp4')
    for item in (small, no_thumb, no_hash, done, text, unknown, video):
        task.process(item)
    module.logger.info.reset_mock()
    task.finish()

    lines = [call.args[0].replace('[FaceRecognitionTask] ', '').strip() for call in module.logger.info.call_args_list]
    assert [line.split(':')[0] for line in lines[:2]] == ['Time(s) to detect faces', 'Time(s) to get face features']
    assert [line for line in lines[2:] if ' time ' not in line] == [
        'Total images: 15', 'Processed successfully: 8', 'Failed: 2', 'Could not be loaded: 1', 'Processing error: 1',
        'Ignored: 4', 'Too small: 1', 'Without thumbnail: 2', 'Already processed: 1', 'Duplicates (result reused): 1',
        'Faces found: 67', 'Images with no faces: 2 (25.0%)', 'Images with 1 face: 1 (12.5%)',
        'Images with 2 faces: 1 (12.5%)', 'Images with 3 to 10 faces: 2 (25.0%)',
        'Images with 11 or more faces: 2 (25.0%)',
        'Total videos: 1', 'Processed successfully: 0', 'Failed: 0', 'Ignored: 1', 'Without thumbnail: 1',
        'Duplicates (result reused): 0']
    assert len([line for line in lines if line.startswith('Average time when')]) == 2

    module.logger.info.reset_mock()
    task.init(configuration())
    task.finish()
    module.logger.info.assert_not_called()


def test_time_of_each_stage_is_divided_by_the_number_of_processes(task_module):
    module = task_module
    module.maxProcesses = 4
    module.updateStats('Images', module.SUCCESS, 5, 2, 1.04)
    module.updateStats('Videos', module.SUCCESS, 10, 0, 4)
    module.updateStats('Images', module.LOAD_ERROR, 100)
    module.logStats()
    assert [call.args[0] for call in module.logger.info.call_args_list[:2]] == [
        '[FaceRecognitionTask] Time(s) to detect faces: 1.3',
        '[FaceRecognitionTask] Time(s) to get face features: 2.5']


@pytest.mark.parametrize('value,status,ignored', [
    (None, ['known'], False), ('', ['known'], False), (' , ', ['known'], False),
    ('known', None, False), ('known', [], False), ('known', ['known'], True), ('known', 'known', True),
    ('known', ['pedo'], False), ('known', ['known', 'pedo'], True),
    ('known,pedo', ['pedo'], True), (' Known , PEDO ', ['known', 'pedo'], True), ('known,pedo', ['other'], False),
])
def test_items_are_ignored_by_hash_database_status(task_module, monkeypatch, value, status, ignored):
    module = task_module
    task = module.FaceRecognitionTask()
    init_without_workers(module, task, configuration({'ignoreHashDBStatus': value}))
    monkeypatch.setattr(module, 'createExternalProcess', Mock(return_value=Worker('ping\n0 0\n')))
    item = Item()
    item.attributes['hashDb:status'] = status
    task.process(item)
    assert ('face_count' not in item.attributes) == ignored
    assert module.itemStats['Images'] == {module.HASHDB_STATUS if ignored else module.SUCCESS: 1}
    task.finish()


def test_failed_setup_is_checked_only_once(task_module):
    module = task_module
    module.checkDependencies.side_effect = RuntimeError('missing onnxruntime')
    for _ in range(3):
        with pytest.raises(RuntimeError, match='missing onnxruntime'):
            worker_task(module).init(configuration())
    assert module.checkDependencies.call_count == 1 and module.activeInstances == 0


def test_task_is_disabled_if_the_first_worker_cannot_start(task_module):
    module = task_module
    module.createExternalProcess.side_effect = OSError('no models')
    for _ in range(3):
        with pytest.raises(OSError, match='no models'):
            worker_task(module).init(configuration())
    assert module.createExternalProcess.call_count == 1 and module.activeInstances == 0


@pytest.mark.parametrize('function', ['checkDependencies', 'createExternalProcess'])
def test_setup_can_be_tried_again_in_the_interface(task_module, function):
    module = task_module
    setup = getattr(module, function)
    effect = setup.side_effect
    setup.side_effect = RuntimeError('not installed')
    task = module.FaceRecognitionTask()
    with pytest.raises(RuntimeError, match='not installed'):
        task.init(configuration())
    assert module.activeInstances == 0
    # the user fixes the installation and searches for an external image again
    setup.side_effect = effect
    task.init(configuration())
    assert task.isEnabled() and module.activeInstances == 1 and module.processQueue.qsize() == 1
    task.finish()


def test_first_worker_is_started_only_once_before_the_items(task_module):
    module = task_module
    tasks = [module.FaceRecognitionTask() for _ in range(3)]
    for task in tasks:
        task.init(configuration())
    assert module.createExternalProcess.call_count == 1
    assert module.numCreatedProcs == 1 and module.processQueue.qsize() == 1
    worker = module.processQueue.queue[0]
    for task in tasks:
        task.finish()
    assert worker.waited


def test_failed_worker_creation_releases_reserved_slot(task_module, monkeypatch):
    module = task_module
    task = module.FaceRecognitionTask()
    init_without_workers(module, task, configuration({'numFaceRecognitionProcesses': '1'}))
    monkeypatch.setattr(module, 'createExternalProcess', Mock(side_effect=OSError('cannot launch python')))
    item = Item()
    task.process(item)
    assert 'face_count' not in item.attributes
    assert module.numCreatedProcs == 0 and module.processQueue.empty()
    task.finish()


def test_disabled_then_enabled_lifecycle_reads_current_configuration(task_module):
    module = task_module
    task = module.FaceRecognitionTask()
    task.init(configuration(enabled=False))
    task.finish()
    module.checkDependencies.assert_not_called()
    task.init(configuration(enabled=True))
    assert task.isEnabled() and module.activeInstances == 1
    task.finish()


def test_dependency_check_command_timeout_and_actionable_failure(task_module, monkeypatch):
    module = task_module
    # Restore the real function, which the standard fixture stubs for lifecycle tests.
    source = Path(__file__).resolve().parents[3] / 'resources/scripts/tasks/FaceRecognitionTask.py'
    namespace = {}
    import ast
    tree = ast.parse(source.read_text(encoding='utf-8'))
    function = next(node for node in tree.body if isinstance(node, ast.FunctionDef) and node.name == 'checkDependencies')
    exec(compile(ast.Module(body=[function], type_ignores=[]), str(source), 'exec'), module.__dict__, namespace)
    check = namespace['checkDependencies']
    run = Mock(return_value=types.SimpleNamespace(returncode=0, stdout='CPUExecutionProvider 0\n', stderr=''))
    monkeypatch.setattr(module.subprocess, 'run', run)
    module.execution_provider = 'cpu'
    assert check() == 0
    command = run.call_args.args[0]
    assert command[-4:] == ['--model', 'auraface', '--execution-provider', 'cpu']
    assert run.call_args.kwargs['timeout'] == 60
    assert run.call_args.kwargs['stdin'] == subprocess.DEVNULL
    run.return_value.stdout = 'other output\nCUDAExecutionProvider 2048\n'
    assert check() == 2048
    run.return_value = types.SimpleNamespace(returncode=1, stdout='', stderr='missing onnxruntime')
    with pytest.raises(RuntimeError, match='pythonPath.*missing onnxruntime'):
        check()


def test_process_arguments_always_reserve_model_directory(task_module, monkeypatch):
    module = task_module
    module.model_dir = None
    module.execution_provider = 'cuda'
    worker = Worker('ping\n')
    popen = Mock(return_value=worker)
    monkeypatch.setattr(module.subprocess, 'Popen', popen)
    monkeypatch.setattr(module.threading.Thread, 'start', lambda self: None)
    assert module.originalCreateExternalProcess() is worker
    assert popen.call_args.args[0][-5:] == ['', 'cuda', 'mobilenetv2', '24', '1']
    assert popen.call_args.kwargs['env']['OPENBLAS_NUM_THREADS'] == '1'

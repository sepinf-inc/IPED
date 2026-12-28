'''
# Python face recognition feature based on RetinaFace (MIT) + AuraFace-v1 (Apache 2.0)
# FaceRecognitionTask.py - Originally by Rui Sant'Ana Junior and Luis Nassif, updated for ONNX-based detection + recognition
# Requirements: See https://github.com/sepinf-inc/IPED/wiki/User-Manual#facerecognition
# If enabled, you can search for faces from the analysis interface, check the options menu.
'''

import os
import time
import subprocess
import threading, queue
import platform
import re
import math
import ast
from collections import Counter, deque

# configuration properties
enableProp = 'enableFaceRecognition'
configFile = 'FaceRecognitionConfig.txt'
numFaceRecognitionProcessesProp = 'numFaceRecognitionProcesses'
maxResolutionProp = 'maxResolution'
insightFaceModelProp = 'insightFaceModel'
detectionModelProp = 'detectionModel'
detSizeProp = 'detSize'
minDetScoreProp = 'minDetScore'
minSizeProp = 'minSize'
minFaceSizeProp = 'minFaceSize'
ignoreHashDBStatusProp = 'ignoreHashDBStatus'
modelDirProp = 'modelDir'
pythonPathProp = 'pythonPath'
executionProviderProp = 'executionProvider'

# External process script
processScript = 'FaceRecognitionProcess.py'

# Maximum number of face recognition processes to run simultaneously
maxProcesses = None
threadsPerProcess = 1
numCreatedProcs = 0
numCreatedProcsLock = threading.Lock()

# Initialized task instances sharing the subprocess pool
activeInstances = 0

# Error found in the setup of the first worker, to not repeat the check in all the other ones. Not used in
# the interface, that has no workers, so the user can fix the problem and try again without restarting it.
setupError = None

from java.lang import System
ipedRoot = System.getProperty('iped.root')

# Do not open console windows on Windows
creationFlags = getattr(subprocess, 'CREATE_NO_WINDOW', 0)

bin = 'python' if platform.system().lower() == 'windows' else 'python3'

model_name = 'auraface'
detection_model = 'mobilenetv2'
max_size = 1024
det_size = 640
min_det_score = 0.7
min_size = 48
min_face_size = 24
ignore_status = frozenset()
model_dir = None
execution_provider = 'auto'

# Protocol strings (must match FaceRecognitionProcess.py)
terminate = 'terminate_process'
imgError = 'image_error'
ping = 'ping'
video = 'video'

# Prefix of the important messages of the subprocesses (must match FaceRecognitionProcess.py)
warning = 'WARNING: '

processQueue = None
cache = {}

initLock = threading.Lock()

# Statistics of images and videos, shown in the log when the processing finishes
SUCCESS = 'Processed successfully'
LOAD_ERROR = 'Could not be loaded'
PROCESS_ERROR = 'Processing error'
TOO_SMALL = 'Too small'
NO_THUMB = 'Without thumbnail'
VIDEO_SUBITEMS = 'Frames processed as subitems'
ALREADY_PROCESSED = 'Already processed'
HASHDB_STATUS = 'Status in the hash database'
DUPLICATE = 'Duplicates (result reused)'
FAILURES = (LOAD_ERROR, PROCESS_ERROR)
IGNORED = (TOO_SMALL, NO_THUMB, VIDEO_SUBITEMS, ALREADY_PROCESSED, HASHDB_STATUS)
FACE_RANGES = ((0, 0, 'No faces'), (1, 1, '1 face'), (2, 2, '2 faces'), (3, 10, '3 to 10 faces'),
               (11, math.inf, '11 or more faces'))

statsLock = threading.Lock()
itemStats = {'Images': Counter(), 'Videos': Counter()}
timeStats = {'Images': Counter(), 'Videos': Counter()}
faceStats = {'Images': Counter(), 'Videos': Counter()}
stageStats = Counter()


def updateStats(kind, result, elapsed=0, faces=None, detectTime=0):
    with statsLock:
        itemStats[kind][result] += 1
        timeStats[kind][result] += elapsed
        if faces is not None:
            faceStats[kind][faces] += 1
            stageStats['detect faces'] += detectTime
            stageStats['get face features'] += elapsed - detectTime


def logStats():
    """Log the statistics of all processed items and clear them."""
    with statsLock:
        # Divided by the number of subprocesses, as they run in parallel
        for stage, elapsed in stageStats.items():
            logger.info(f'[FaceRecognitionTask] Time(s) to {stage}: {elapsed / maxProcesses:.1f}')
        stageStats.clear()
        for kind in itemStats:
            items, times, faces = itemStats[kind], timeStats[kind], faceStats[kind]
            total = sum(items.values())
            if total == 0:
                continue

            def log(level, label, value):
                logger.info('[FaceRecognitionTask] ' + '  ' * level + label + ': ' + str(value))

            def logGroup(label, results):
                log(1, label, sum(items[result] for result in results))
                for result in results:
                    if items[result]:
                        log(2, result, items[result])

            def logAverage(label, results):
                count = sum(items[result] for result in results)
                if count:
                    log(1, label, round(1000 * sum(times[result] for result in results) / count))

            log(0, 'Total ' + kind.lower(), total)
            log(1, SUCCESS, items[SUCCESS])
            logGroup('Failed', FAILURES)
            logGroup('Ignored', IGNORED)
            log(1, DUPLICATE, items[DUPLICATE])
            # These times do not include the wait for an available subprocess
            logAverage('Average time when successful (ms)', (SUCCESS,))
            logAverage('Average time when failed (ms)', FAILURES)
            log(1, 'Total subprocess time (s)', round(sum(times.values()), 1))
            if items[SUCCESS]:
                log(1, 'Faces found', sum(count * found for count, found in faces.items()))
                for first, last, label in FACE_RANGES:
                    found = sum(found for count, found in faces.items() if first <= count <= last)
                    log(2, kind + ' with ' + label.lower(), f'{found} ({100 * found / items[SUCCESS]:.1f}%)')
            for counter in (items, times, faces):
                counter.clear()


def log_stderr(proc):
    for line in iter(proc.stderr.readline, ''):
        # The messages of ONNX Runtime have null characters (UTF-16) on Windows and codes of colors
        line = re.sub(r'\x1b\[[0-9;]*m', '', line.replace('\0', '')).strip()
        if line:
            proc.lastMessages.append(line)
            log = logger.warn if line.startswith(warning) else logger.info if proc.showMessages else logger.debug
            log("[FaceRecognitionTask] Process-" + str(proc.pid) + " stderr: " + line)
    proc.stderr.close()


def getLastMessages(proc):
    """Return the last messages of a stopped subprocess, to be shown with its error."""
    proc.stderrThread.join(2)
    return ''.join(' | ' + line for line in list(proc.lastMessages))


def stopExternalProcess(proc, graceful=False):
    """Reap a worker even when its protocol or pipes are broken."""
    try:
        if proc.poll() is None:
            if graceful:
                try:
                    print(terminate, file=proc.stdin, flush=True)
                    proc.wait(timeout=2)
                except Exception:
                    proc.kill()
            else:
                proc.kill()
        proc.wait(timeout=5)
    except Exception as exc:
        logger.warn('[FaceRecognitionTask] Error stopping subprocess: ' + str(exc))
    finally:
        for stream in (proc.stdin, proc.stdout):
            try:
                stream.close()
            except Exception:
                pass


def discardExternalProcess(proc):
    global numCreatedProcs
    stopExternalProcess(proc)
    with numCreatedProcsLock:
        numCreatedProcs -= 1


def acquireExternalProcess():
    """Reserve a slot or wait, rechecking slots freed by failed workers."""
    global numCreatedProcs
    deadline = time.monotonic() + 300
    while True:
        try:
            return processQueue.get_nowait()
        except queue.Empty:
            pass
        with numCreatedProcsLock:
            create = numCreatedProcs < maxProcesses
            if create:
                numCreatedProcs += 1
        if create:
            try:
                return createExternalProcess()
            except Exception:
                with numCreatedProcsLock:
                    numCreatedProcs -= 1
                raise
        remaining = deadline - time.monotonic()
        if remaining <= 0:
            raise RuntimeError('Timed out waiting for face recognition subprocess after 5 min')
        try:
            return processQueue.get(timeout=min(1, remaining))
        except queue.Empty:
            continue


def checkDependencies():
    """Check the Python used by the processes and return the memory (MB) of the GPU, or 0 to use the CPU."""
    command = [bin, os.path.join(ipedRoot, 'scripts', 'tasks', processScript),
               '--check-dependencies', '--model', model_name,
               '--execution-provider', execution_provider]
    try:
        # This is a noninteractive probe; never inherit the JVM launcher's input pipe.
        result = subprocess.run(command, stdin=subprocess.DEVNULL, capture_output=True, universal_newlines=True,
                                encoding='utf-8', errors='replace', env=buildSubprocessEnv(), timeout=60,
                                creationflags=creationFlags)
        if result.returncode != 0:
            raise RuntimeError((result.stderr or result.stdout or
                                'dependency check exited with status ' + str(result.returncode)).strip())
        # The last words are the execution provider and the memory of the GPU
        provider, gpuMemory = result.stdout.split()[-2:]
        logger.info('[FaceRecognitionTask] Using ' + provider + ', GPU memory: ' + gpuMemory + ' MB')
        return int(gpuMemory)
    except Exception as exc:
        raise RuntimeError("Face recognition Python setup failed for '" + str(bin) +
                           "'. Configure pythonPath to the intended conda/virtual environment "
                           "and install its face recognition dependencies. " + str(exc)) from exc

# Build subprocess environment: inherit current env but prepend conda/venv Library\bin and Scripts
# so that CUDA/cuDNN DLLs next to the configured python executable are found by onnxruntime.
def buildSubprocessEnv():
    # UTF-8 pipes on both ends: the default (Windows ANSI code page) cannot pass all file paths
    env = dict(os.environ, PYTHONUTF8='1', PYTHONIOENCODING='utf-8')
    # NumPy reserves about 32 MB per CPU thread, up to 750 MB, to multiply large matrices, which is not needed here
    env['OPENBLAS_NUM_THREADS'] = '1'
    if bin and bin != 'python' and bin != 'python3':
        python_dir = os.path.dirname(os.path.abspath(bin))
        extra_paths = [
            python_dir,
            os.path.join(python_dir, 'Scripts'),
            os.path.join(python_dir, 'Library', 'bin'),
            os.path.join(python_dir, 'Library', 'mingw-w64', 'bin'),
        ]
        existing = env.get('PATH', '')
        env['PATH'] = os.pathsep.join(p for p in extra_paths if os.path.isdir(p)) + os.pathsep + existing
    return env

# Start external process, check if it is alive and ping to test communication
def createExternalProcess():
    proc = None
    env = buildSubprocessEnv()
    # Messages of all subprocesses are similar, so show only the ones of the first, which may download the models
    isFirst = processQueue is None
    (logger.info if isFirst else logger.debug)("[FaceRecognitionTask] Starting subprocess: " + str(bin))
    for i in range(3):
        if proc is None or proc.poll() is not None:
            args_list = [bin, os.path.join(ipedRoot, 'scripts', 'tasks', processScript),
                         str(max_size), model_name, str(det_size), str(min_det_score),
                         model_dir or '', execution_provider, detection_model, str(min_face_size),
                         str(threadsPerProcess)]
            try:
                proc = subprocess.Popen(args_list,
                                        stdout=subprocess.PIPE, stdin=subprocess.PIPE, stderr=subprocess.PIPE, universal_newlines=True,
                                        encoding='utf-8', errors='replace', env=env, creationflags=creationFlags)
            except Exception as e:
                logger.error("[FaceRecognitionTask] Failed to launch subprocess (attempt " + str(i+1) + "): " + str(e))
                logger.error("[FaceRecognitionTask] Command: " + str(args_list))
                proc = None
                continue

            # Start logging stderr immediately so model-download/import errors are visible
            from threading import Thread
            proc.showMessages = isFirst
            proc.lastMessages = deque(maxlen=15)
            proc.stderrThread = Thread(target=log_stderr, args=(proc,))
            proc.stderrThread.daemon = True
            proc.stderrThread.start()

        if pingExternalProcess(proc):
            return proc
        else:
            stopExternalProcess(proc)
            logger.error("[FaceRecognitionTask] Subprocess did not start (attempt " + str(i+1) + ")" + getLastMessages(proc))
            proc = None

    raise Exception("Error creating external face recognition process! Check that '" + str(bin) + "' has the required dependencies (onnxruntime, opencv-python, numpy, pillow) and that the models are in '" + str(model_dir) + "' or can be downloaded. See the subprocess messages in the log.")

def pingExternalProcess(proc):
    try:
        print(ping, file=proc.stdin, flush=True)
        line = proc.stdout.readline().strip()
        if line == ping:
            return True
    except Exception as exc:
        # Normal if it finished after reaching its limit of images. If it did not start, its messages are logged
        logger.debug('[FaceRecognitionTask] No answer from Process-' + str(proc.pid) + ': ' + str(exc))
    return False


def readResponse(proc):
    """Validate the complete response before publishing any item attributes."""
    line = proc.stdout.readline().strip()
    if line == imgError:
        return None
    if not line:
        raise RuntimeError('The subprocess finished without a response')
    count, detectTime = line.split()
    count, detectTime = int(count), float(detectTime)
    if count < 0 or count > 100000:
        raise ValueError('Invalid face count: ' + line)
    locations = []
    for _ in range(count):
        location = ast.literal_eval(proc.stdout.readline())
        if (not isinstance(location, (list, tuple)) or len(location) != 4 or
                any(type(value) is not int for value in location) or
                location[2] <= location[0] or location[1] <= location[3]):
            raise ValueError('Invalid face bounding box')
        locations.append(list(location))
    encodings = []
    for _ in range(count):
        encoding = [float(value) for value in proc.stdout.readline().split()]
        if len(encoding) != 512 or not all(math.isfinite(value) for value in encoding):
            raise ValueError('Invalid face embedding: expected 512 finite values')
        normSquared = sum(value * value for value in encoding)
        if abs(normSquared - 1) > 0.001:
            raise ValueError('Invalid face embedding: expected unit L2 norm')
        encodings.append(encoding)
    return locations, encodings, detectTime


def parseStatus(values):
    return frozenset(str(value).strip().lower() for value in values) - {''}


def isStatusIgnored(status):
    """Check if the status of an item, found in the hash database, is one of those configured to be ignored."""
    if status is None or not ignore_status:
        return False
    return not ignore_status.isdisjoint(parseStatus([status] if isinstance(status, str) else status))


class FaceRecognitionTask:

    enabled = None
    videoSubitems = False

    # Set in each instance by PythonTask.java, it is None in the interface
    worker = None

    def isEnabled(self):
        return False if FaceRecognitionTask.enabled is None else FaceRecognitionTask.enabled

    def getConfigurables(self):
        from iped.engine.config import DefaultTaskPropertiesConfig
        return [DefaultTaskPropertiesConfig(enableProp, configFile)]

    # Initialize shared configuration once for each processing/GUI lifecycle.
    def init(self, configuration):
        global activeInstances, maxProcesses, threadsPerProcess, bin, max_size, model_name, detection_model
        global det_size, min_det_score, min_size, min_face_size, ignore_status, model_dir, execution_provider
        global processQueue, numCreatedProcs, setupError
        with initLock:
            if getattr(self, '_initialized', False):
                return
            taskConfig = configuration.getTaskConfigurable(configFile)
            if activeInstances == 0:
                FaceRecognitionTask.enabled = taskConfig.isEnabled()
            if not FaceRecognitionTask.enabled:
                return
            if activeInstances == 0:
                extraProps = taskConfig.getConfiguration()

                def propertyValue(name, default):
                    value = extraProps.getProperty(name)
                    return default if value is None or not str(value).strip() else str(value).strip()

                maxProcesses = int(propertyValue(numFaceRecognitionProcessesProp, 0))
                if maxProcesses < 1 and propertyValue(numFaceRecognitionProcessesProp, None) is not None:
                    raise ValueError('Face recognition process count must be positive')
                max_size = int(propertyValue(maxResolutionProp, 1024))
                model_name = propertyValue(insightFaceModelProp, 'auraface')
                detection_model = propertyValue(detectionModelProp, 'mobilenetv2')
                det_size = int(propertyValue(detSizeProp, 640))
                min_det_score = float(propertyValue(minDetScoreProp, 0.7))
                min_size = int(propertyValue(minSizeProp, 48))
                min_face_size = int(propertyValue(minFaceSizeProp, 24))
                ignore_status = parseStatus(propertyValue(ignoreHashDBStatusProp, '').split(','))
                execution_provider = propertyValue(executionProviderProp, 'auto')
                if model_name not in ('auraface', 'buffalo_l', 'buffalo_s'):
                    raise ValueError('Unsupported insightFaceModel: ' + model_name)
                if detection_model not in ('mobilenetv2', 'resnet50'):
                    raise ValueError('Unsupported detectionModel: ' + detection_model)
                if execution_provider not in ('auto', 'cpu', 'cuda'):
                    raise ValueError('executionProvider must be auto, cpu or cuda')
                if max_size < 1 or det_size < 1 or min_size < 1 or min_face_size < 0:
                    raise ValueError('Face recognition image sizes must be positive')
                if not math.isfinite(min_det_score) or not 0 <= min_det_score <= 1:
                    raise ValueError('minDetScore must be between 0 and 1')
                defaultPython = (os.path.join(ipedRoot, 'python', 'python')
                                 if platform.system().lower() == 'windows' else 'python3')
                bin = propertyValue(pythonPathProp, defaultPython)
                model_dir = propertyValue(modelDirProp, os.path.join(ipedRoot, 'models', 'insightface'))
                if setupError is not None:
                    raise setupError
                try:
                    gpuMemory = checkDependencies()
                    if maxProcesses < 1:
                        maxProcesses = max(1, numThreads // 2)
                        if gpuMemory > 0:
                            # A few processes are enough to use the GPU, and each one needs almost 1 GB of its memory
                            maxProcesses = min(4, maxProcesses, max(1, round(gpuMemory / 2048)))
                    threadsPerProcess = max(1, min(4, numThreads // 2 // maxProcesses))
                    # The first process may download the models, which can be slow, so start it before
                    # processing the items. If it fails, the task is disabled.
                    firstProcess = createExternalProcess()
                except Exception as exc:
                    if self.worker is not None:
                        setupError = exc
                    raise
                from iped.engine.config import VideoThumbsConfig
                videoConfig = configuration.findObject(VideoThumbsConfig)
                FaceRecognitionTask.videoSubitems = videoConfig.getVideoThumbsSubitems()
                cache.clear()
                processQueue = queue.Queue(maxProcesses)
                processQueue.put(firstProcess)
                numCreatedProcs = 1
            activeInstances += 1
            self._initialized = True

    # The last initialized instance owns shutdown, including a single GUI instance.
    def finish(self):
        global activeInstances, processQueue, numCreatedProcs, maxProcesses
        with initLock:
            if not getattr(self, '_initialized', False):
                return
            self._initialized = False
            activeInstances -= 1
            if activeInstances:
                return
            while processQueue is not None:
                try:
                    proc = processQueue.get_nowait()
                except queue.Empty:
                    break
                stopExternalProcess(proc, graceful=True)
            with numCreatedProcsLock:
                numCreatedProcs = 0
            logStats()
            processQueue = None
            maxProcesses = None
            cache.clear()
            FaceRecognitionTask.enabled = None
            FaceRecognitionTask.videoSubitems = False

    def cacheResults(self, hash, locations, encodings, count):
        cache[hash + '_locations'] = locations
        cache[hash + '_encodings'] = encodings
        cache[hash + '_count'] = count

    # This function is executed on all case items
    def process(self, item):

        # Only images and videos are processed
        mediaType = item.getMediaType()
        mediaType = '' if mediaType is None else mediaType.toString()
        isVideo = mediaType.startswith('video')
        if not isVideo and not mediaType.startswith('image'):
            return
        kind = 'Videos' if isVideo else 'Images'

        hash = item.getHash()
        if hash is None or not item.getExtraAttribute('hasThumb'):
            updateStats(kind, NO_THUMB)
            return

        from iped.properties import ExtraProperties

        # Ignore small images
        try:
            width = int(item.getMetadata().get(ExtraProperties.IMAGE_META_PREFIX + 'Width'))
            height = int(item.getMetadata().get(ExtraProperties.IMAGE_META_PREFIX + 'Height'))
            tooSmall = width < min_size or height < min_size
        except:
            tooSmall = False
        if tooSmall:
            updateStats(kind, TOO_SMALL)
            return

        # don't process it again (in the report generation for example)
        face_count = item.getExtraAttribute(ExtraProperties.FACE_COUNT)
        if face_count is not None:
            updateStats(kind, ALREADY_PROCESSED)
            return

        if isStatusIgnored(item.getExtraAttribute(ExtraProperties.HASHDB_STATUS)):
            updateStats(kind, HASHDB_STATUS)
            return

        if isVideo and FaceRecognitionTask.videoSubitems:
            updateStats(kind, VIDEO_SUBITEMS)
            return

        # reuse cached results
        face_locations = cache.get(hash + '_locations')
        face_encodings = cache.get(hash + '_encodings')
        face_count = cache.get(hash + '_count')
        if face_count is not None:
            updateStats(kind, DUPLICATE)
            if face_count >= 0:
                item.setExtraAttribute(ExtraProperties.FACE_COUNT, face_count)
                item.setExtraAttribute(ExtraProperties.FACE_MODEL, model_name)
                if face_locations is not None and face_encodings is not None:
                    if len(face_locations) > 0 and len(face_encodings) > 0:
                        item.setExtraAttribute(ExtraProperties.FACE_LOCATIONS, face_locations)
                        item.setExtraAttribute(ExtraProperties.FACE_ENCODINGS, face_encodings)
            return

        try:
            # Get tiff:Orientation attribute
            tiff_orient = int(item.getMetadata().get("image:tiff:Orientation"))
        except:
            # If item has no tiff:Orientation attribute
            tiff_orient = 1

        proc = None
        t1 = None
        try:
            # Load absolute path
            img_path = None
            if item.getViewFile() is not None and os.path.exists(item.getViewFile().getAbsolutePath()):
                img_path = item.getViewFile().getAbsolutePath()
            elif item.hasPreview():
                from iped.engine.preview import PreviewRepositoryManager
                img_path = PreviewRepositoryManager.get(moduleDir).readPreview(item, True).getFile().getAbsolutePath()
            if img_path is not None:
                tiff_orient = 1
            elif isVideo:
                updateStats(kind, NO_THUMB)
                return
            else:
                img_path = item.getTempFile().getAbsolutePath()

            proc = acquireExternalProcess()
            # Other processes in the queue may also have finished, after reaching their limit of images
            while not pingExternalProcess(proc):
                discardExternalProcess(proc)
                proc = None
                proc = acquireExternalProcess()

            # Messages about each image are only useful to investigate a problem
            proc.showMessages = False
            proc.lastMessages.clear()
            t1 = time.monotonic()
            print(img_path, file=proc.stdin, flush=True)
            print(video if isVideo else str(tiff_orient), file=proc.stdin, flush=True)
            response = readResponse(proc)
            if response is None:
                updateStats(kind, LOAD_ERROR, time.monotonic() - t1)
                logger.debug('[FaceRecognitionTask] Error loading image ' + str(item.getPath()))
                self.cacheResults(hash, [], [], -1)
                return
            face_locations, face_encodings, detectTime = response
            face_encodings = list(map(javaConverter.toKnnVector, face_encodings))
            face_count = len(face_locations)
            elapsed = time.monotonic() - t1
        except Exception as exc:
            messages = ''
            if proc is not None:
                discardExternalProcess(proc)
                messages = getLastMessages(proc)
                proc = None
            updateStats(kind, PROCESS_ERROR, 0 if t1 is None else time.monotonic() - t1)
            logger.error('[FaceRecognitionTask] Face recognition failed for ' +
                         str(item.getPath()) + ': ' + str(exc) + messages)
            return
        finally:
            if proc is not None:
                processQueue.put(proc)

        if face_count:
            item.setExtraAttribute(ExtraProperties.FACE_LOCATIONS, face_locations)
            item.setExtraAttribute(ExtraProperties.FACE_ENCODINGS, face_encodings)
        item.setExtraAttribute(ExtraProperties.FACE_COUNT, face_count)
        item.setExtraAttribute(ExtraProperties.FACE_MODEL, model_name)
        self.cacheResults(hash, face_locations, face_encodings, face_count)
        updateStats(kind, SUCCESS, elapsed, face_count, detectTime)

# Python nudity detection based on yahoo open_nsfw algorithm.
# You need to install pillow, keras, and tensorflow backend.
# Tested on Windows with python 3.8.6, pillow 8.1.0, keras 2.4.3, tensorflow 2.4.1.
# On Linux, you must also install jep (pip install jep) and include jep.so in LD_LIBRARY_PATH.

# If computed thumbnail will be reused or computed again
useImageThumbs = True

# Number of images or video frames to be processed at the same time
batchSize = 50

# Max number of threads allowed to enter code between semaphore.acquire() and semaphore.release()
# This can be set if your GPU does not have enough memory to use all threads with configured 'batchSize'
maxThreads = None

import traceback
import io
import time
import sys
from java.lang import System

enableProp = 'enableYahooNSFWDetection'
targetSize = (224, 224)
videoFramesTime = 0
arrayConvTime = 0
predictTime = 0
loadImgTime = 0
enabled = False
semaphore = None
modelName = 'nsfw-keras-1.0.0'

# Managed cache, shared by different cases. It is set by the java side because of 'usesCache' below
cache = None
imageKeyPrefix = None
videoKeyPrefix = None

def loadModel():
    model = caseData.getCaseObject('nsfw_model')
    if model is None:
        file = System.getProperty('iped.root') + '/models/' + modelName + '.h5'
        from keras.models import load_model
        model = load_model(file)
        x = np.zeros((1, 224, 224, 3))
        #compile predict function to be used by multiple threads
        model.predict(x)
        caseData.putCaseObject('nsfw_model', model)
        logger.info('Loaded NSFW model ' + file)
        from java.util.concurrent import ConcurrentHashMap
        caseData.putCaseObject('nsfw_score_cache', ConcurrentHashMap())
    
    return model

def createSemaphore():
    if maxThreads is None:
        return
    global semaphore
    semaphore = caseData.getCaseObject('nsfw_semaphore')
    if(semaphore is None):
        from java.util.concurrent import Semaphore
        semaphore = Semaphore(maxThreads)
        caseData.putCaseObject('nsfw_semaphore', semaphore)
    return semaphore
   
def isImage(item):
    return item.getMediaType() is not None and item.getMediaType().toString().startswith('image')
       
def isSupportedVideo(item):
    return item.getMediaType() is not None and item.getMediaType().toString().startswith('video') and (item.getViewFile() is not None or item.hasPreview())
    
def supported(item):
    return item.getLength() is not None and item.getLength() > 0 and (isImage(item) or isSupportedVideo(item))

# The settings that change the score are part of the key, because the cache can be shared by different cases
def cacheKey(item):
    return (videoKeyPrefix if isSupportedVideo(item) else imageKeyPrefix) + item.getHash()

def getCachedScore(item):
    if cache is None or item.getHash() is None:
        return None
    entry = cache.get(cacheKey(item))
    return None if entry is None else entry['score']

# Stores the score in the cache of duplicates of this case and in the managed cache
def cacheScore(item, score):
    if item.getHash() is None:
        return
    score = float(score)
    caseData.getCaseObject('nsfw_score_cache').put(item.getHash(), score)
    if cache is not None:
        cache.put(cacheKey(item), {'score': score})

def convertJavaByteArray(byteArray):
    global arrayConvTime
    t = time.time()
    if len(byteArray) == 0:
        result = b''
    else:
        try:
            # a direct buffer is exposed to python by the buffer protocol, what is much faster than converting byte by byte
            result = bytes(memoryview(javaConverter.toDirectBuffer(byteArray)))
        except Exception:
            # IPED versions without the converter method
            result = bytes(b % 256 for b in byteArray)
    arrayConvTime += time.time() - t
    return result
    
def loadRawImage(input):
    global loadImgTime 
    t = time.time()
    img = PilImage.open(io.BytesIO(input))
    img = img.convert('RGB')
    img = img.resize(targetSize, PilImage.NEAREST)
    loadImgTime += time.time() - t
    return img

'''
Main class
'''
class NSFWNudityDetectTask:

    usesCache = True

    def __init__(self):
        self.itemList = []
        self.nextTaskList = []
        self.imageList = []

    def isEnabled(self):
        return enabled
        
    def processQueueEnd(self):
        return True
        
    def getConfigurables(self):
        from iped.engine.config import EnableTaskProperty
        return [EnableTaskProperty(enableProp)]
    
    def init(self, configuration):
        global enabled
        enabled = configuration.getEnableTaskProperty(enableProp)
        if not enabled:
            return
        global PilImage, np
        from PIL import Image as PilImage
        import numpy as np
        loadModel()
        createSemaphore()

        global imageKeyPrefix, videoKeyPrefix
        from iped.engine.config import ImageThumbTaskConfig, VideoThumbsConfig
        from iped.engine.task.video import VideoThumbTask
        imageInput = 'thumb' + str(configuration.findObject(ImageThumbTaskConfig).getThumbSize()) if useImageThumbs else 'file'
        imageKeyPrefix = modelName + '/' + imageInput + ':'
        videoKeyPrefix = modelName + '/video/' + VideoThumbTask.getCacheSettings(configuration.findObject(VideoThumbsConfig)) + ':'
    
    def finish(self):
        num_finishes = caseData.getCaseObject('num_finishes')
        if num_finishes is None:
            num_finishes = 0;
        num_finishes += 1
        caseData.putCaseObject('num_finishes', num_finishes)
        
        if num_finishes == numThreads:
            logger.info('Time(s) to get video frames: ' + str(videoFramesTime / numThreads))
            logger.info('Time(s) to convert java arrays: ' + str(arrayConvTime / numThreads))
            logger.info('Time(s) to NSFW prediction: ' + str(predictTime / numThreads))
            logger.info('Time(s) to load images: ' + str(loadImgTime / numThreads))
    
    
    def sendToNextTask(self, item):
        if not item.isQueueEnd() and item not in self.itemList and item not in self.nextTaskList:
            self.javaTask.sendToNextTaskSuper(item)
        
        if len(self.nextTaskList) > 0:
            localList = list(self.nextTaskList)
            self.nextTaskList.clear()
            for i in localList:
                self.javaTask.sendToNextTaskSuper(i)
            
        if item.isQueueEnd():
            self.javaTask.sendToNextTaskSuper(item)
    
    def isToProcessBatch(self, item):
        size = len(self.itemList)
        return size >= batchSize or (size > 0 and item.isQueueEnd())
    
    
    def process(self, item):
    
        if not item.isQueueEnd() and not supported(item):
            return
            
        try:
            if item.getHash() is not None:
                score = caseData.getCaseObject('nsfw_score_cache').get(item.getHash())
                if score is None:
                    score = getCachedScore(item)
                if score is not None:
                    item.setExtraAttribute('nsfw_nudity_score', score)
                    return
            
            #print('Processing ' + item.getPath())
            img = None
            
            if isSupportedVideo(item):
                processVideoFrames(item)
                return
                
            from keras.preprocessing import image
                
            if isImage(item) and not useImageThumbs and item.getTempFile() is not None:
                img_path = item.getTempFile().getAbsolutePath()
                img = image.load_img(img_path, target_size=targetSize)
                
            if isImage(item) and useImageThumbs and item.getExtraAttribute('hasThumb'):
                input = convertJavaByteArray(item.getThumb())
                img = loadRawImage(input)
                
            if not item.isQueueEnd():
                if img is None:    
                    item.setExtraAttribute('nsfw_error', 1)
                    return
                from tensorflow.keras import utils
                x = utils.img_to_array(img)
                self.imageList.append(x)
                self.itemList.append(item)
            
        except Exception as e:
            item.setExtraAttribute('nsfw_error', 2)
            raise e
            
        if self.isToProcessBatch(item):
            processImages(self.imageList, self.itemList)
            self.nextTaskList.extend(self.itemList)
            self.itemList.clear()
            self.imageList.clear()
    
    
def processVideoFrames(item):
    global videoFramesTime
    t = time.time()
    imgFile = None
    if item.getViewFile() is not None and os.path.exists(item.getViewFile().getAbsolutePath()):
        imgFile = item.getViewFile()
    elif item.hasPreview():
        from iped.engine.preview import PreviewRepositoryManager
        imgFile = PreviewRepositoryManager.get(moduleDir).readPreview(item, True).getFile()
    frames = ImageUtil.getBmpFrames(imgFile)
    videoFramesTime += time.time() - t 
    list = []
    scores = []
    numFrames = frames.size()
    for i in range(numFrames):
        input = convertJavaByteArray(frames.get(i))
        img = loadRawImage(input)
        from tensorflow.keras import utils
        x = utils.img_to_array(img)
        list.append(x)
        if batchSize == 1 or (i > 0 and i % batchSize == 0) or i == (numFrames - 1):
            preds = makePrediction(list)
            for i in range(len(list)):
                scores.append(preds[i][1])
            list.clear()
    
    finalScore = videoScore(scores)
    item.setExtraAttribute('nsfw_nudity_score', finalScore)
    cacheScore(item, finalScore)
    
def videoScore(scores):
    scores.sort(reverse=True)
    weight = 1
    mult = 0.7
    div = 0
    sum = 0
    for v in scores:
        div += weight
        sum += v * weight
        weight *= mult
    if div > 0:
        sum /= div
    return float(sum * 100)

def processImages(imageList, itemList):
    logger.debug('Processing batch of ' + str(len(imageList)) + " images.")
    preds = makePrediction(imageList)
    for i in range(len(itemList)):
        # a python float is always converted to a java Double, a numpy scalar depends on the jep and numpy versions
        score = float(preds[i][1] * 100)
        itemList[i].setExtraAttribute('nsfw_nudity_score', score)
        cacheScore(itemList[i], score)

def makePrediction(list):
    global predictTime 
    t = time.time()
    x = np.stack(list, axis=0)
    from keras.applications.imagenet_utils import preprocess_input
    x = preprocess_input(x)
    model = loadModel()
    try:
        if semaphore is not None:
            semaphore.acquire()

        preds = model.predict(x)
        predictTime += time.time() - t
        return preds
    finally:
        if semaphore is not None:
            semaphore.release()
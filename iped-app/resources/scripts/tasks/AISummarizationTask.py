# Python AI summarization task. For dependency installation instructions, see
# conf/AISummarizationConfig.txt.
import time
import json
import re
import threading
from datetime import datetime
from typing import List, Any, Dict, Tuple, Optional

# configuration properties
enableProp = 'enableAISummarization'
parsersToUseProp = 'parsersToUse'
minimumContentLengthProp = 'minimumContentLength' # Minimum item content length 
remoteServiceAddressProp = 'remoteServiceAddress'
configFile = 'AISummarizationConfig.txt'

INTERNAL_CHAT_MIMES = {
    "application/x-whatsapp-chat",
    "application/x-telegram-chat",
    "application/x-threema-chat",
}
EXTERNAL_CHAT_MIME_PREFIX = "application/x-ufed-chat-preview"
UFED_INTERNAL_EQUIVALENT_CHAT_MIMES = {
    "application/x-ufed-chat-preview-whatsapp",
    "application/x-ufed-chat-preview-telegram",
    "application/x-ufed-chat-preview-threema",
}

# Remote service communication parameters
BUSY_SLEEP_TIME = 10.0
NONBUSY_SLEEP_TIME = 1.0
MAX_ATTEMPTS_NONBUSY_RETRIES = 10
CONNECTION_TIMEOUT = 5
REQUEST_TIMEOUT = 7200 # 7200 seconds = 2 hours

# Remote service communication parameters (configurable props)
busySleepTimeProp = 'busySleepTime'
nonBusySleepTimeProp = 'nonBusySleepTime'
maxAttemptsNonBusyRetriesProp = 'maxAttemptsNonBusyRetries'
connectionTimeoutProp = 'connectionTimeout'
requestTimeoutProp = 'requestTimeout'

# NEW: chat analysis / questions config
enableChatAnalysisProp = 'enableChatAnalysis'
questionsProp = 'questions'
questionAttributesProp = 'questionAttributes'

# Statistics keys used to aggregate results across workers
statsNumFinishesKey = 'ai_summarization_num_finishes'
statsProcessedChatsKey = 'ai_summarization_processed_chats'
statsProcessedCharsKey = 'ai_summarization_processed_chars'
statsElapsedTimeKey = 'ai_summarization_elapsed_time'
statsNextProgressLogKey = 'ai_summarization_next_progress_log'
statsProgressLogInterval = 100

statsLock = threading.Lock()


def _validate_optional_dependencies():
    """
    Validate dependencies used only when this task is enabled.

    These imports must not be at module scope: exported cases can load the task
    script on machines whose Python environment does not include these packages.
    """
    try:
        import requests
        import urllib3
        from bs4 import BeautifulSoup
    except ImportError as exc:
        package = exc.name or "unknown"
        raise RuntimeError(
            f"[AISummarizationTask]: Missing Python dependency '{package}'. "
            "Install requests and beautifulsoup4 in the Python environment used by IPED. "
            "See conf/AISummarizationConfig.txt for installation instructions."
        ) from exc

    urllib3.disable_warnings(urllib3.exceptions.InsecureRequestWarning)



def _parse_list_prop(raw: Optional[str]) -> List[str]:
    """
    Parse a config property that may be a JSON list like
    ["q1", "q2"] or a comma/semicolon-separated string.
    """
    if not raw:
        return []
    raw = raw.strip()
    if not raw:
        return []

    # Try JSON list first
    try:
        val = json.loads(raw)
        if isinstance(val, list):
            return [str(v) for v in val]
    except Exception:
        pass

    # Fallback: comma or semicolon separated
    sep = ';' if ';' in raw else ','
    return [p.strip() for p in raw.split(sep) if p.strip()]


def _parse_score(value: Any, attr_name: str, item_name: str) -> int:
    """
    Convert an answer returned by the remote service to an integer score.
    Invalid values (None, non-numeric text, NaN, etc.) are logged and mapped to 0,
    the same default used for missing answers.
    """
    try:
        return int(float(value))
    except (TypeError, ValueError, OverflowError):
        logger.warn(
            f"[AISummarizationTask]: Warning - Invalid score '{value}' for "
            f"'{attr_name}' in {item_name}; using 0."
        )
        return 0



#--------------------------------------------------------
# Helper functions for the remote service error handling
#-------------------------------------------------------

def _normalize(resp: Any) -> Dict[str, Any]:
    """Standardize into {ok, code, http_status, data?, message?, request_id?}."""
    status = resp.status_code
    try:
        body = resp.json()
    except Exception:
        body = None

    # Pass-through if server already uses the standard contract
    if isinstance(body, dict) and "ok" in body and "http_status" in body:
        return body

    if resp.ok:
        return {
            "ok": True,
            "code": "OK",
            "http_status": status,
            "data": (body if isinstance(body, dict) else {"raw": body}),
        }

    # Ensure message is never None for logs
    msg = None
    if isinstance(body, dict):
        # Common places where a message may live
        msg = (
            body.get("message")
            or (body.get("data") or {}).get("message")
            or (body.get("error") or {}).get("message")
            or (body.get("data") or {}).get("detail")
        )
    if not msg:
        msg = resp.text or f"HTTP {status}"

    return {"ok": False, "code": "HTTP_ERROR", "http_status": status, "message": msg}


def _fmt_error(res: Dict[str, Any]) -> str:
    """
    Build a human-friendly one-liner from a normalized error dict.
    Never returns 'None' for the message; includes request_id when provided.
    """
    code = (res.get("code") or "UNKNOWN").upper()
    http_status = res.get("http_status")
    request_id = res.get("request_id") or (res.get("data") or {}).get("request_id")

    # pick the most informative message available and trim it a bit
    message = (
        res.get("message")
        or (res.get("data") or {}).get("message")
        or (res.get("error") or {}).get("message")
        or (res.get("data") or {}).get("detail")
        or (f"HTTP {http_status}" if http_status else "No message available")
    )
    msg = str(message).strip()
    if len(msg) > 500:
        msg = msg[:497] + "..."

    parts = [code]
    if http_status is not None:
        parts.append(f"({http_status})")
    parts.append(f': "{msg}"')
    if request_id:
        parts.append(f"[request_id={request_id}]")
    return " ".join(parts)


#--------------------------------------------------------
# Remote service communication
#--------------------------------------------------------

def create_summaries_request(
    msgs: list[dict],
    base_url: str = "127.0.0.1:1111",
    *,
    questions: Optional[List[str]] = None,  # NEW
    BUSY_SLEEP: float =  BUSY_SLEEP_TIME,
    NONBUSY_SLEEP: float = NONBUSY_SLEEP_TIME,
    MAX_ATTEMPTS_NONBUSY: int = MAX_ATTEMPTS_NONBUSY_RETRIES,
    CONNECTION_TIMEOUT: int = CONNECTION_TIMEOUT,
    REQUEST_TIMEOUT: int = REQUEST_TIMEOUT,
) -> Dict[str, Any]:
    """
    - BUSY (code == 'BUSY'): retry forever, sleeping BUSY_SLEEP each time.
    - Other errors: retry up to MAX_ATTEMPTS_NONBUSY with NONBUSY_SLEEP between attempts.

    NOTE: Logging is improved; logic is unchanged.
    """
    import requests

    #Trocar para https
    url = f"https://{base_url}/api/create_summaries_from_msgs"
    attempts_other = 0

    while True:
        try:
            payload: Dict[str, Any] = {"msgs": msgs}
            if questions:                    # NEW
                payload["questions"] = questions
            resp = requests.post(url, json=payload, verify=False, timeout=(CONNECTION_TIMEOUT, REQUEST_TIMEOUT))
            res = _normalize(resp)
        except requests.exceptions.Timeout:
            res = {
                "ok": False,
                "code": "TIMEOUT",
                "http_status": 408,
                "message": "Request timed out.",
            }
            logger.error(f"[AISummarizationTask]: Error - Request timed out after long time: {REQUEST_TIMEOUT} seconds.")
            res["ok"] = False
            return res
        except requests.exceptions.ConnectionError as e:
            res = {
                "ok": False,
                "code": "CONNECTION_ERROR",
                "http_status": 503,
                "message": str(e),
            }
        except requests.exceptions.RequestException as e:
            res = {
                "ok": False,
                "code": "CLIENT_ERROR",
                "http_status": 500,
                "message": str(e),
            }
        except Exception as e:
            res = {
                "ok": False,
                "code": "UNKNOWN_ERROR",
                "http_status": 500,
                "message": str(e),
            }

        if res.get("ok"):
            return res

        code = (res.get("code") or "").upper()

        # Only BUSY loops forever (unchanged)
        if code == "BUSY":
            logger.info(f"[AISummarizationTask]: BUSY - retrying in {max(0.1, BUSY_SLEEP)}s.")
            time.sleep(max(0.1, BUSY_SLEEP))
            continue

        # Non-BUSY: bounded retries (unchanged)
        attempts_other += 1
        if attempts_other >= MAX_ATTEMPTS_NONBUSY:
            # Final error log with nice formatting
            logger.error(f"[AISummarizationTask]: Error - tried {attempts_other} times - {_fmt_error(res)}")
            res["ok"] = False
            return res

        # Intermediate warning with nice formatting
        logger.warn(f"[AISummarizationTask]: Warning - tried {attempts_other} times - {_fmt_error(res)}")
        time.sleep(max(0.1, NONBUSY_SLEEP))


#--------------------------------------------------------
# Helper functions for the chat parsing
#--------------------------------------------------------


def _clean_timestamp(raw: str) -> str:
    """
    Normaliza carimbos como "2023-01-08 19:38:20-0300"
    para ISO 8601 ("2023-01-08T19:38:20-03:00").
    Se não conseguir entender, devolve o texto original.
    """
    # First extract just the timestamp part
    #timestamp_pattern = r'\d{4}-\d{2}-\d{2} \d{2}:\d{2}:\d{2} ?[+\-]\d{2}:\d{2}'
    timestamp_pattern = r'\d{4}-\d{2}-\d{2} \d{2}:\d{2}:\d{2}(?: ?(?:[+\-]\d{2}:?\d{2}|Z))'
    match = re.search(timestamp_pattern, raw)
    
    if match:
        txt = match.group()
    else:
        logger.warn(f'[AISummarizationTask]: Warning - No timestamp found in {raw}')
        return raw
    
    # Now clean the extracted timestamp
    try:
        # "2023-01-08 19:38:20Z"
        dt = datetime.strptime(txt, "%Y-%m-%d %H:%M:%S%z")
        return dt.isoformat()
    except ValueError:
        pass
    try:
        # "2023-01-08 19:38:20 -03:00"
        dt = datetime.strptime(txt, "%Y-%m-%d %H:%M:%S %z")
        return dt.isoformat()
    except ValueError:
        pass
    try:
        # "2023-01-08 19:38:20-0300"
        # normalize "-0300" → "-03:00"
        txt_norm = re.sub(r'([+\-]\d{2})(\d{2})$', r'\1:\2', txt)
        dt = datetime.strptime(txt_norm, "%Y-%m-%d %H:%M:%S%z")
        return dt.isoformat()
    except ValueError:
        logger.warn(f'[AISummarizationTask]: Could not parse timestamp {txt}')
        return txt


def _extract_text_nodes(tag: Any) -> str:
    """
    Concatena somente os nós-texto “soltos” dentro de *tag*.
    Ignora <br>, <span>, etc.
    """


    from bs4 import NavigableString

    parts = [t.strip() for t in tag.contents
             if isinstance(t, NavigableString) and t.strip()]
    return " ".join(parts)

def getMessagesFromChatHTML(html_text: str) -> Tuple[List[Dict], int]:
    from bs4 import BeautifulSoup

    html_text = html_text.replace('<br/>', '')
    soup = BeautifulSoup(html_text, "html.parser")
    msgs: list[dict] = []

    len_mgs_content = 0

    for block in soup.select("div.linha"):
        msg_div = block.find("div", class_=["incoming", "outgoing"])

        if msg_div is None:  # linha de sistema / vazia
            continue

        if msg_div.find("div", class_=["systemmessage"]):
            continue

        msg_id = block.get('id')

        direction = ("received"
                     if "incoming" in msg_div["class"]
                     else "sent")

        forwarded = False
        if msg_div.find("span", class_=["fwd"]):
            forwarded = True

        name_span = msg_div.find("span", class_="name") or msg_div.find("span")
        if name_span and "time" in (name_span.get("class") or []):
            name_span = None
        name = name_span.get_text(" ", strip=True) if name_span else ""

        #print(msg_div.prettify())
        timestamp_span = msg_div.find("span", class_="time")
        if not timestamp_span:
            logger.warn(f"[AISummarizationTask]: Warning - No span timestamp in {msg_div.prettify()}")
            continue  # melhor do que timestamp=None
        timestamp_raw = timestamp_span.get_text(" ", strip=True)
        timestamp = _clean_timestamp(timestamp_raw) if timestamp_raw else None
        if not timestamp:
            logger.warn(f"[AISummarizationTask]: Warning - No span timestamp in {msg_div.prettify()}")
            continue

        # -------------------------------------------------------------------#
        # 1) transcrição de áudio (fica em <i> … </i>)
        # -------------------------------------------------------------------#
        content = ""
        kind = ""
        
        i_tag = msg_div.find("i")
        if i_tag and msg_div.find("div", class_=["audioImg"]) and "Recovered message" not in i_tag.get_text(" ", strip=True):
            content = i_tag.get_text(" ", strip=True)
            kind = "audio transcription"


        # -------------------------------------------------------------------#
        # 2) anexo (áudio / vídeo / outro)
        # -------------------------------------------------------------------#
        if not content and not kind:
            #kind = "other"

            # áudio ➜ ícone <div class="audioImg">
            if msg_div.find("div", class_="audioImg"):
                kind = "audio"
            elif msg_div.find("div", class_="imageImg"):
                kind = "image"
            elif msg_div.find("div", class_="videoImg"):
                kind = "video"
            # vídeo ou imagem ➜ thumbnail <img class="thumb" … title="video|image">
            else:
                thumb = msg_div.find("img", class_="thumb")
                if thumb:
                    title = (thumb.get("title") or "").lower()
                    if "video" in title:
                        kind = "video"
                    elif "image" in title:
                        kind = "image"
                    elif "file" in title:
                        kind = "file"
                    else:
                        kind = "attachment"  # fallback

            #a_tag = msg_div.find("a", href=True)
            #if a_tag:
            #    content = f" "


        if kind and not content:
            caption = _extract_text_nodes(msg_div)  # pode vir vazio
            if caption:
                content = caption
    
        # -------------------------------------------------------------------#
        # 3) texto “puro”
        # -------------------------------------------------------------------#

        if not content and not kind:
            content = _extract_text_nodes(msg_div)
            kind = "text"        
            
        # ainda vazio? provavelmente só thumbs ou attachments sem link → pula
        if kind in ("text", "audio transcription"):
            content = (content or "").strip()
            if not content:
                continue
        
        len_mgs_content = len_mgs_content + len(content)

        msgs.append(
            {
                "id":msg_id,
                "content": content,
                "timestamp": timestamp,
                "direction": direction,
                "name": name,
                "forwarded": forwarded,
                "kind": kind
            }
        )

    return msgs, len_mgs_content




# The main class name must be equal to the script file name without .py extension
# One instance of this class is created by each processing thread and each thread calls the implemented methods of its own object.
class AISummarizationTask:


    def __init__(self):
        self.enabled = False
        self.remoteServiceAddress = None
        self.parsersToUse = "internal"
        self.minimumContentLength = 0

        # Remote service communication parameters (defaults can be overridden by props)
        self.busySleepTime: float = BUSY_SLEEP_TIME
        self.nonBusySleepTime: float = NONBUSY_SLEEP_TIME
        self.maxAttemptsNonBusyRetries: int = MAX_ATTEMPTS_NONBUSY_RETRIES
        self.connectionTimeout: int = CONNECTION_TIMEOUT
        self.requestTimeout: int = REQUEST_TIMEOUT

        # NEW: chat analysis / questions
        self.enableChatAnalysis = False
        self.questions: List[str] = []
        self.questionAttributes: List[str] = []

        # Per-worker statistics, aggregated across workers in finish().
        self.processedChatsCount = 0
        self.processedChatsChars = 0
        self.processedChatsElapsedTime = 0.0

        return

    # Returns if this task is enabled or not. This could access options read by init() method.
    def isEnabled(self):
        return self.enabled

    # Returns an optional list of configurable objects that can load/save parameters from/to config files. 
    def getConfigurables(self):
        from iped.engine.config import DefaultTaskPropertiesConfig
        return [DefaultTaskPropertiesConfig(enableProp, configFile)]

    # Do some task initialization, like reading options, custom config files or model.
    # It is executed when application starts by each processing thread on its own class instance.
    def init(self, configuration):
        taskConfig = configuration.getTaskConfigurable(configFile)
        self.enabled = taskConfig.isEnabled()
        if not self.enabled:
            return

        from iped.exception import IPEDException

        try:
            _validate_optional_dependencies()
        except RuntimeError as e:
            logger.error(str(e))
            self.enabled = False
            self.worker.exception = IPEDException(str(e))
            raise

        extraProps = taskConfig.getConfiguration()
        self.remoteServiceAddress = extraProps.getProperty(remoteServiceAddressProp)
        if not self.remoteServiceAddress:
            logger.error('[AISummarizationTask]: Error: Task enabled but remoteServiceAddress not set on config file.')
            self.enabled = False
            self.worker.exception = IPEDException(f"[AISummarizationTask]: Error: Task enabled but remoteServiceAddress not set on config file.")
            raise Exception(f"[AISummarizationTask]: Error: Task enabled but remoteServiceAddress not set on config file.")

        rawParsersToUse = (extraProps.getProperty(parsersToUseProp) or "internal").strip().lower()
        if rawParsersToUse not in ("internal", "external"):
            logger.warn(
                f"[AISummarizationTask]: Warning - Invalid '{parsersToUseProp}' value "
                f"'{rawParsersToUse}', using 'internal'."
            )
            rawParsersToUse = "internal"
        self.parsersToUse = rawParsersToUse

        self.minimumContentLength = int(extraProps.getProperty(minimumContentLengthProp) or 0)

        # Remote service communication parameters
        # Keep existing hard-coded values as defaults when props are absent/invalid.
        try:
            raw = extraProps.getProperty(busySleepTimeProp)
            if raw is not None and str(raw).strip() != "":
                self.busySleepTime = float(raw)
        except Exception:
            logger.warn(f"[AISummarizationTask]: Warning - Invalid '{busySleepTimeProp}', using default {BUSY_SLEEP_TIME}.")

        try:
            raw = extraProps.getProperty(nonBusySleepTimeProp)
            if raw is not None and str(raw).strip() != "":
                self.nonBusySleepTime = float(raw)
        except Exception:
            logger.warn(f"[AISummarizationTask]: Warning - Invalid '{nonBusySleepTimeProp}', using default {NONBUSY_SLEEP_TIME}.")

        try:
            raw = extraProps.getProperty(maxAttemptsNonBusyRetriesProp)
            if raw is not None and str(raw).strip() != "":
                self.maxAttemptsNonBusyRetries = int(raw)
        except Exception:
            logger.warn(
                f"[AISummarizationTask]: Warning - Invalid '{maxAttemptsNonBusyRetriesProp}', "
                f"using default {MAX_ATTEMPTS_NONBUSY_RETRIES}."
            )

        try:
            raw = extraProps.getProperty(connectionTimeoutProp)
            if raw is not None and str(raw).strip() != "":
                self.connectionTimeout = int(raw)
        except Exception:
            logger.warn(
                f"[AISummarizationTask]: Warning - Invalid '{connectionTimeoutProp}', using default {CONNECTION_TIMEOUT}."
            )

        try:
            raw = extraProps.getProperty(requestTimeoutProp)
            if raw is not None and str(raw).strip() != "":
                self.requestTimeout = int(raw)
        except Exception:
            logger.warn(f"[AISummarizationTask]: Warning - Invalid '{requestTimeoutProp}', using default {REQUEST_TIMEOUT}.")
        
        # NEW: chat analysis-related options
        self.enableChatAnalysis = (extraProps.getProperty(enableChatAnalysisProp) or "").lower() == "true"
        if self.enableChatAnalysis:
            self.questions = _parse_list_prop(extraProps.getProperty(questionsProp))
            self.questionAttributes = _parse_list_prop(extraProps.getProperty(questionAttributesProp))


        if self.enableChatAnalysis and (len(self.questions) == 0 or len(self.questionAttributes) == 0):
            logger.error("[AISummarizationTask]: Error - 'questions' and 'questionAttributes' are not set.")
            self.worker.exception = IPEDException(f"[AISummarizationTask]: Error - 'questions' and 'questionAttributes' are not set.")
            raise Exception(f"[AISummarizationTask]: Error - 'questions' and 'questionAttributes' are not set.")

        if self.enableChatAnalysis and len(self.questions) != len(self.questionAttributes):
            logger.error("[AISummarizationTask]: Error - 'questions' and 'questionAttributes' have different sizes.")
            self.worker.exception = IPEDException(f"[AISummarizationTask]: Error - 'questions' and 'questionAttributes' have different sizes.")
            raise Exception(f"[AISummarizationTask]: Error - 'questions' and 'questionAttributes' have different sizes.")

        return


    def processChat(self, item):
        from iped.exception import IPEDException
        from iped.properties import ExtraProperties
        if item.getExtraAttribute(ExtraProperties.SUMMARY) is not None:
            return

        # Skip empty chats     
        if (item.getMetadata().get(ExtraProperties.COMMUNICATION_PREFIX + "isEmpty")  or "").lower() == "true":
            return

        start_time = time.time()
        inputStream = item.getBufferedInputStream()
        try:
            raw_bytes = inputStream.readAllBytes()
        finally:
            inputStream.close()

        chatHtml = bytes(b & 0xFF for b in raw_bytes).decode('utf-8', errors='replace')
        msgs, total_len = getMessagesFromChatHTML(chatHtml)
        if len(msgs) == 0 or total_len == 0 or total_len < self.minimumContentLength:
            return

        questions = None
        if self.enableChatAnalysis and self.questions:
            questions = self.questions

        res = create_summaries_request(
            msgs,
            self.remoteServiceAddress,
            questions=questions,
            BUSY_SLEEP=self.busySleepTime,
            NONBUSY_SLEEP=self.nonBusySleepTime,
            MAX_ATTEMPTS_NONBUSY=self.maxAttemptsNonBusyRetries,
            CONNECTION_TIMEOUT=self.connectionTimeout,
            REQUEST_TIMEOUT=self.requestTimeout,
        )
        
        if not res["ok"]:
            logger.error(f"[AISummarizationTask]: Error {item.getName()} - {res['code']} ({res['http_status']}): {res.get('message')}")
            # Exit - server connection problem
            self.worker.exception = IPEDException(f"[AISummarizationTask]: Error {item.getName()} - {res['code']} ({res['http_status']}): {res.get('message')}")
            raise Exception(f"[AISummarizationTask]: Error {item.getName()} - {res['code']} ({res['http_status']}): {res.get('message')}")


        #summaries = res["data"]["summaries"] 

        #if len(summaries) == 0:
        #    logger.error(f"[AISummarizationTask]: Error - No summaries returned for {item.getName()}, this should not happen as we send only messages with content")
        #    return

        #item.setExtraAttribute(ExtraProperties.SUMMARY, summaries)

        data = res.get("data")
        if not isinstance(data, list):
            logger.error(
                f"[AISummarizationTask]: Error - Unexpected response format for "
                f"{item.getName()}, expected list of results."
            )
            return

        # ----------------------------------------------------------
        # 1) Extract summaries
        # 2) Build per-attribute arrays of answers (one entry per chunk)
        # ----------------------------------------------------------
        chunk_summaries: List[str] = []
        chunk_ids: List[str] = []

        per_attr_answers: Dict[str, List[str]] = {}
        if self.enableChatAnalysis and self.questions and self.questionAttributes:
            # initialize one list per configured attribute
            per_attr_answers = {attr: [] for attr in self.questionAttributes}

        for idx, entry in enumerate(data):
            if not isinstance(entry, dict):
                logger.warn(
                    f"[AISummarizationTask]: Warning - Result entry {idx} for "
                    f"{item.getName()} is not a dict; skipping."
                )
                continue

            # --- summaries ---
            summary = entry.get("summary")
            if not isinstance(summary, str) or not summary.strip():
                # Skip the whole chunk (including its answers), so the analysis
                # arrays stay aligned with the summaries shown by SummaryViewer.
                logger.warn(
                    f"[AISummarizationTask]: Warning - Result entry {idx} for "
                    f"{item.getName()} has no summary; skipping."
                )
                continue

            chunk_summaries.append(summary)
            # Keep chunk ids aligned with the summaries, even when an id is missing.
            chunk_id = entry.get("chunk_id")
            chunk_ids.append(
                chunk_id if isinstance(chunk_id, str) and chunk_id.strip() else ""
            )

            # --- answers per question / attribute ---
            if per_attr_answers:
                answers = entry.get("answers")
                if not isinstance(answers, list):
                    # If this chunk has no answers list, append "0" for each attribute to keep lengths aligned
                    for attr in self.questionAttributes:
                        per_attr_answers[attr].append(0)
                    continue

                # For each question index, append its answer to the corresponding attribute array
                for q_idx, attr_name in enumerate(self.questionAttributes):
                    if q_idx < len(answers):
                        per_attr_answers[attr_name].append(_parse_score(answers[q_idx], attr_name, item.getName()))
                    else:
                        # No answer for this question in this chunk → default "0"
                        per_attr_answers[attr_name].append(0)

        if len(chunk_summaries) == 0:
            logger.error(
                f"[AISummarizationTask]: Error - No summaries returned for {item.getName()}, "
                "this should not happen as we send only messages with content"
            )
            return

        # Store all chunk summaries (same attribute as before)
        item.setExtraAttribute(ExtraProperties.SUMMARY, chunk_summaries)

        # Store chunk ids
        item.setExtraAttribute(ExtraProperties.CHUNK_IDS, chunk_ids)

        # Store per-question arrays in their respective attributes
        for attr_name, values in per_attr_answers.items():
            full_attr_name = f"ai:analysis:{attr_name}"
            try:
                item.setExtraAttribute(full_attr_name, values)
            except Exception as e:
                logger.warn(
                    f"[AISummarizationTask]: Warning - Could not set attribute "
                    f"{full_attr_name} for {item.getName()}: {e}"
                )

        elapsed_time = time.time() - start_time
        self.processedChatsCount += 1
        self.processedChatsChars += total_len
        self.processedChatsElapsedTime += elapsed_time
        self._updateAndLogProgressStats(total_len, elapsed_time)

    def _updateAndLogProgressStats(self, chat_chars: int, elapsed_time: float):
        with statsLock:
            total_processed_chats = caseData.getCaseObject(statsProcessedChatsKey) or 0
            total_processed_chars = caseData.getCaseObject(statsProcessedCharsKey) or 0
            total_elapsed_time = caseData.getCaseObject(statsElapsedTimeKey) or 0.0
            next_progress_log = caseData.getCaseObject(statsNextProgressLogKey) or statsProgressLogInterval

            total_processed_chats += 1
            total_processed_chars += chat_chars
            total_elapsed_time += elapsed_time

            caseData.putCaseObject(statsProcessedChatsKey, total_processed_chats)
            caseData.putCaseObject(statsProcessedCharsKey, total_processed_chars)
            caseData.putCaseObject(statsElapsedTimeKey, total_elapsed_time)

            if total_processed_chats >= next_progress_log:
                logger.info('AISummarizationTask: Progress - chats processed: ' + str(total_processed_chats))
                logger.info('AISummarizationTask: Progress - average chat characters processed: ' + str(round(total_processed_chars / total_processed_chats, 3)))
                logger.info('AISummarizationTask: Progress - average processing time per chat (s): ' + str(round(total_elapsed_time / total_processed_chats, 3)))
                caseData.putCaseObject(statsNextProgressLogKey, next_progress_log + statsProgressLogInterval)

    
    # Process an Item object. This method is executed on all case items.
    # It can access any method of Item class and store results as a new extra attribute.
    def process(self, item):
        if not self.enabled:
            return

        mediaType = item.getMediaType().toString()

        # "internal" uses IPED-native chat parsers and only UFED previews that do not
        # have an equivalent internal parser, avoiding duplicate summarization.
        if self.parsersToUse == "internal":
            if mediaType in INTERNAL_CHAT_MIMES:
                self.processChat(item)
                return
            if mediaType.startswith(EXTERNAL_CHAT_MIME_PREFIX) and mediaType not in UFED_INTERNAL_EQUIVALENT_CHAT_MIMES:
                self.processChat(item)
            return

        # "external" uses only UFED chat previews.
        if mediaType.startswith(EXTERNAL_CHAT_MIME_PREFIX):
            self.processChat(item)
            return


    # Called when task processing is finished. Can be used to cleanup resources.
    # Objects "ipedCase" and "searcher" are provided, so case can be queried for items and bookmarks can be created.
    def finish(self):
        with statsLock:
            num_finishes = caseData.getCaseObject(statsNumFinishesKey)
            if num_finishes is None:
                num_finishes = 0
            num_finishes += 1
            caseData.putCaseObject(statsNumFinishesKey, num_finishes)

            total_processed_chats = caseData.getCaseObject(statsProcessedChatsKey) or 0
            total_processed_chars = caseData.getCaseObject(statsProcessedCharsKey) or 0
            total_elapsed_time = caseData.getCaseObject(statsElapsedTimeKey) or 0.0

            if num_finishes == numThreads and total_processed_chats > 0:
                logger.info('AISummarizationTask: Chats processed: ' + str(total_processed_chats))
                logger.info('AISummarizationTask: Total chat characters processed: ' + str(total_processed_chars))
                logger.info('AISummarizationTask: Average chat characters processed: ' + str(round(total_processed_chars / total_processed_chats, 3)))
                logger.info('AISummarizationTask: Average processing time per chat (s): ' + str(round(total_elapsed_time / total_processed_chats, 3)))
        return
        

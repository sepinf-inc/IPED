package iped.parsers.python;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.util.Collection;
import java.util.HashSet;
import java.util.Map;
import java.util.Map.Entry;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;

import org.apache.tika.annotation.TikaComponent;
import org.apache.tika.exception.TikaException;
import org.apache.tika.io.TikaInputStream;
import org.apache.tika.metadata.Metadata;
import org.apache.tika.mime.MediaType;
import org.apache.tika.parser.AbstractParser;
import org.apache.tika.parser.ParseContext;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.xml.sax.ContentHandler;
import org.xml.sax.SAXException;

import iped.configuration.IConfigurationDirectory;
import iped.parsers.standard.StandardParser;
import iped.parsers.util.Messages;
import jep.Jep;
import jep.JepConfig;
import jep.JepException;
import jep.MainInterpreter;
import jep.PyConfig;
import jep.SharedInterpreter;

@TikaComponent(name = "iped-python-parser", spi = false)
public class PythonParser extends AbstractParser {

    /**
     * 
     */
    private static final long serialVersionUID = 1L;

    private static final Logger LOGGER = LoggerFactory.getLogger(PythonParser.class);

    public static final String PYTHON_PARSERS_FOLDER = "PYTHON_PARSERS_FOLDER";

    public static final String JEP_NOT_FOUND = Messages.getString("PythonModule.JepNotFound") + " ";
    public static final String DISABLED = " " + Messages.getString("PythonModule.ModuleDisabled") + " ";
    public static final String SEE_MANUAL = Messages.getString("PythonModule.SeeManual");

    /**
     * Interpreter of the current thread. A jep interpreter can only be used and
     * closed by the thread that created it, see {@link #closeJep()}.
     */
    private static final ThreadLocal<Jep> threadJep = new ThreadLocal<>();

    /** Script instances loaded into the current thread interpreter. */
    private static final ThreadLocal<Set<String>> threadInstances = ThreadLocal.withInitial(HashSet::new);
    private static final Map<MediaType, PythonParser> mediaToParserMap = new ConcurrentHashMap<>();
    private static final Map<MediaType, Integer> mediaTypesToQueueOrder = new ConcurrentHashMap<>();
    private static final AtomicBoolean jepNotFoundPrinted = new AtomicBoolean();
    private static boolean inited = false;

    private File scriptFile;

    static {
        // fix for https://github.com/sepinf-inc/IPED/issues/586
        try {
            JepConfig config = new JepConfig();
            config.setClassEnquirer(JEPClassFinder.getInstance());
            config.redirectStdErr(System.err);
            config.redirectStdout(System.out);
            SharedInterpreter.setConfig(config);

            if (System.getProperty("os.name").toLowerCase().startsWith("windows")) {
                String ipedRoot = System.getProperty(IConfigurationDirectory.IPED_ROOT);
                if (ipedRoot != null && new File(ipedRoot).exists()) {
                    PyConfig pyConfig = new PyConfig();
                    String pythonHome = ipedRoot + "/python";
                    pyConfig.setPythonHome(pythonHome);
                    pyConfig.setIgnoreEnvironmentFlag(1);
                    pyConfig.setNoUserSiteDirectory(1);
                    MainInterpreter.setInitParams(pyConfig);
                    System.load(pythonHome + "/vcruntime140.dll");
                    System.load(pythonHome + "/python39.dll");
                    MainInterpreter.setJepLibraryPath(pythonHome + "/Lib/site-packages/jep/jep.dll");
                }
            }

        } catch (JepException e1) {
            throw new RuntimeException(e1);
        }
    }

    @SuppressWarnings("unchecked")
    public PythonParser(){

        synchronized (this.getClass()) {
            if (inited) {
                return;
            }
            inited = true;

            File pythonParsersFolder = new File(System.getProperty(PYTHON_PARSERS_FOLDER));
            File[] scripts = pythonParsersFolder.listFiles();
            if (scripts != null) {
                for (File file : scripts) {
                    if (!file.isFile()) {
                        continue;
                    }
                    PythonParser parser = new PythonParser(file);
                    Jep jep = null;
                    try {
                        jep = getJep();
                        if (jep == null) {
                            return;
                        }
                        Collection<String> mediaTypes = (Collection<String>) jep
                                .invoke(parser.getInstanceMethod("getSupportedTypes"), new ParseContext());

                        for (String mt : mediaTypes) {
                            mediaToParserMap.put(MediaType.parse(mt), parser);
                        }

                    } catch (JepException e) {
                        if (e.toString().contains("ModuleNotFoundError")) {
                            String msg = e.getMessage() + ". " + file.getName() + DISABLED + SEE_MANUAL;
                            LOGGER.error(msg);
                            e.printStackTrace();
                            continue;
                        } else {
                            throw new RuntimeException(e);
                        }
                    }
                    try {
                        Map<String, Number> map = (Map<String, Number>) jep
                                .invoke(parser.getInstanceMethod("getSupportedTypesQueueOrder"));
                        for (Entry<String, Number> entry : map.entrySet()) {
                            mediaTypesToQueueOrder.put(MediaType.parse(entry.getKey()), entry.getValue().intValue());
                        }

                    } catch (JepException e) {
                        if (e.toString().contains(" has no attribute ")) {
                            // optional method, ignore.
                        } else {
                            throw new RuntimeException(e);
                        }
                    }
                }
            }
        }

    }

    public static final Map<MediaType, Integer> getMediaTypesToQueueOrder() {
        return mediaTypesToQueueOrder;
    }

    public PythonParser(File script) {
        this.scriptFile = script;
    }

    @Override
    public Set<MediaType> getSupportedTypes(ParseContext context) {
        return mediaToParserMap.keySet();
    }

    public static Jep getJep() throws JepException {
        Jep jep = threadJep.get();
        if (jep == null) {
            jep = getNewJep();
            if (jep != null) {
                threadJep.set(jep);
                threadInstances.get().clear();
            }
        }
        return jep;
    }

    /**
     * Closes the interpreter of the current thread, if any. Threads that used
     * Python parsers or tasks should call it before ending: there is no way to
     * close an interpreter from another thread, so it would leak its native
     * resources. A later {@link #getJep()} on this thread creates a new one.
     */
    public static void closeJep() throws JepException {
        Jep jep = threadJep.get();
        threadJep.remove();
        threadInstances.remove();
        if (jep != null) {
            jep.close();
        }
    }

    private static Jep getNewJep() throws JepException {

        Jep jep;
        try {
            jep = new SharedInterpreter();

        } catch (Throwable e) {
            if (e instanceof UnsatisfiedLinkError || e.getCause() instanceof UnsatisfiedLinkError) {
                if (!jepNotFoundPrinted.getAndSet(true)) {
                    String msg = JEP_NOT_FOUND + SEE_MANUAL;
                    LOGGER.error(msg);
                    e.printStackTrace();
                }
                return null;
            } else {
                throw e;
            }
        }

        // setGlobalVar(jep, "logger", LOGGER); //$NON-NLS-1$

        return jep;
    }

    private void loadScript(Jep jep) throws JepException {

        if (jep == null) {
            return;
        }

        jep.eval("import sys");
        jep.eval("sys.path.append('" + scriptFile.getParentFile().getAbsolutePath().replace("\\", "\\\\") + "')");

        String className = getClassName();
        String moduleName = className;

        jep.eval("import " + moduleName);

        String instanceName = getInstanceName();
        String eval = instanceName + " = " + moduleName + "." + className + "()";
        jep.eval(eval);

    }

    private String getClassName() {
        return scriptFile.getName().replace(".py", "");
    }

    private String getInstanceName() {
        return getClassName().toLowerCase() + "_thread_" + Thread.currentThread().threadId();
    }

    private String getInstanceMethod(String function) throws JepException {
        String instanceName = getInstanceName();
        Set<String> loaded = threadInstances.get();
        if (!loaded.contains(instanceName)) {
            loadScript(getJep());
            loaded.add(instanceName);
        }
        String ret = instanceName + "." + function;
        return ret;
    }

    public String getName(String contentType) {
        MediaType type = MediaType.parse(contentType);
        return mediaToParserMap.get(type).getClassName();
    }

    @Override
    public void parse(TikaInputStream stream, ContentHandler handler, Metadata metadata, ParseContext context)
            throws IOException, SAXException, TikaException {

        MediaType type = MediaType.parse(metadata.get(StandardParser.INDEXER_CONTENT_TYPE));
        mediaToParserMap.get(type).pythonParse(stream, handler, metadata, context);

    }

    private void pythonParse(InputStream stream, ContentHandler handler, Metadata metadata, ParseContext context)
            throws IOException, SAXException, TikaException {

        try {
            getJep().invoke(getInstanceMethod("parse"), stream, handler, metadata, context);

        } catch (JepException e) {
            throw new TikaException("Error from " + getClassName(), e);
        }

    }

}

/*
 * Copyright 2012-2014, Luis Filipe da Cruz Nassif
 * 
 * This file is part of Indexador e Processador de EvidÃªncias Digitais (IPED).
 *
 * IPED is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * IPED is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with IPED.  If not, see <http://www.gnu.org/licenses/>.
 */
package iped.engine.task;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.UnsupportedEncodingException;
import java.util.Collections;
import java.util.List;

import javax.script.Bindings;
import javax.script.Invocable;
import javax.script.ScriptContext;
import javax.script.ScriptEngine;
import javax.script.ScriptEngineManager;
import javax.script.ScriptException;

import iped.configuration.Configurable;
import iped.data.IItem;
import iped.engine.config.ConfigurationManager;
import iped.engine.data.IPEDSource;
import iped.engine.search.IPEDSearcher;

public class ScriptTask extends AbstractTask {

    private static IPEDSource ipedCase;
    private static int numInstances = 0;

    /**
     * Longest prototype or scope chain whose Nashorn proto filter is created
     * before the workers start, see {@link #warmUpNashorn(ScriptEngine)}.
     */
    private static final int NASHORN_WARMUP_CHAIN_LENGTH = 64;

    private static boolean nashornWarmedUp = false;

    private File scriptFile;
    private ScriptEngine engine;
    private Invocable inv;
    private String scriptName;

    public ScriptTask(File scriptFile) {
        this.scriptFile = scriptFile;
        try {
            loadScript(this.scriptFile);

        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    public void loadScript(File file)
            throws IOException, ScriptException, UnsupportedEncodingException, NoSuchMethodException {

        try (InputStreamReader reader = new InputStreamReader(new FileInputStream(file), "UTF-8")) { //$NON-NLS-1$

            ScriptEngineManager manager = new ScriptEngineManager();
            String ext = file.getName().substring(file.getName().lastIndexOf('.') + 1);
            engine = manager.getEngineByExtension(ext);
            warmUpNashorn(engine);
            Bindings bindings = engine.getBindings(ScriptContext.ENGINE_SCOPE);
            // bindings.put("polyglot.js.nashorn-compat", true);
            engine.eval(reader);
            inv = (Invocable) engine;
        }

    }

    /**
     * Nashorn (still in 15.7) caches the method handles that walk up prototype
     * chains in a static ArrayList shared by all engines (PROTO_FILTERS in
     * ScriptObject), filled without synchronization the first time a property
     * is found at each depth. Workers linking their first call sites at the
     * same time race on it: the list gets spurious null slots and
     * ArrayList.add can throw ArrayIndexOutOfBoundsException, which aborts the
     * processing. Reading a property at the end of a long chain once, before
     * the workers start, fills every depth up to that length, so the workers
     * only read the list. As the list is static, this also protects the other
     * Nashorn engines used by the workers (JS carvers, regex validators...).
     */
    private static synchronized void warmUpNashorn(ScriptEngine engine) throws ScriptException {
        if (nashornWarmedUp || !engine.getFactory().getEngineName().contains("Nashorn")) {
            return;
        }
        engine.eval("(function() { var o = { x: 0 }; for (var i = 0; i < " + NASHORN_WARMUP_CHAIN_LENGTH
                + "; i++) { o = Object.create(o); } return o.x; })()");
        nashornWarmedUp = true;
    }

    @Override
    public List<Configurable<?>> getConfigurables() {
        try {
            List<Configurable<?>> configs = (List<Configurable<?>>) inv.invokeFunction("getConfigurables");
            return configs != null ? configs : Collections.emptyList();

        } catch (NoSuchMethodException | ScriptException e) {
            throw new RuntimeException(e);
        }
    }

    @Override
    public void init(ConfigurationManager configurationManager) throws Exception {

        engine.put("caseData", this.caseData); //$NON-NLS-1$
        engine.put("moduleDir", this.output); //$NON-NLS-1$
        engine.put("worker", this.worker); //$NON-NLS-1$
        engine.put("stats", this.stats); //$NON-NLS-1$

        scriptName = (String) inv.invokeFunction("getName"); //$NON-NLS-1$

        inv.invokeFunction("init", configurationManager); //$NON-NLS-1$

        numInstances++;
    }

    @Override
    public void finish() throws Exception {

        if (ipedCase == null)
            ipedCase = new IPEDSource(this.output.getParentFile(), worker.writer);

        try {
            IPEDSearcher searcher = new IPEDSearcher(ipedCase);

            engine.put("ipedCase", ipedCase); //$NON-NLS-1$
            engine.put("searcher", searcher); //$NON-NLS-1$

            inv.invokeFunction("finish"); //$NON-NLS-1$

        } finally {
            // remove references to heavy objects
            engine.getBindings(ScriptContext.ENGINE_SCOPE).clear();
            if (--numInstances == 0)
                ipedCase.close();
        }
    }

    @Override
    public void process(IItem e) throws Exception {
        inv.invokeFunction("process", e); //$NON-NLS-1$
    }

    @Override
    public String getName() {
        return scriptName;
    }

}

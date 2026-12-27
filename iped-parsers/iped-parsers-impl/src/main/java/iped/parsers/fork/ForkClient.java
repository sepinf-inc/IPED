/*
 * Licensed to the Apache Software Foundation (ASF) under one or more
 * contributor license agreements.  See the NOTICE file distributed with
 * this work for additional information regarding copyright ownership.
 * The ASF licenses this file to You under the Apache License, Version 2.0
 * (the "License"); you may not use this file except in compliance with
 * the License.  You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package iped.parsers.fork;


import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.NotSerializableException;
import java.io.Serializable;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import org.apache.tika.exception.TikaException;
import org.apache.tika.extractor.EmbeddedDocumentExtractor;
import org.apache.tika.metadata.Metadata;
import org.apache.tika.parser.ParseContext;
import org.apache.tika.sax.TeeContentHandler;
import org.apache.tika.utils.ProcessUtils;
import org.apache.tika.utils.SystemUtils;
import org.xml.sax.ContentHandler;

import iped.parsers.util.ComputeThumb;
import iped.parsers.util.ItemInfo;
import iped.parsers.util.OCROutputFolder;
import iped.utils.ChildProcessArgs;

class ForkClient {
    private final List<ForkResource> resources = new ArrayList<>();

    private final ClassLoader loader;

    private final Process process;

    private final DataOutputStream output;

    private final DataInputStream input;

    private final InputStream error;

    private volatile int filesProcessed = 0;

    /**
     *
     * @param tikaDir
     *            directory containing jars from which to start the child server and
     *            load the Parser
     * @param pluginDir
     *            directory with more jars, may be null
     * @param parserFactoryFactory
     *            factory to send to child process to build parser upon arrival
     * @param java
     *            java commandline to use for the commandline server
     * @throws IOException
     * @throws TikaException
     */
    public ForkClient(Path tikaDir, Path pluginDir, ParserFactoryFactory parserFactoryFactory, List<String> java,
            TimeoutLimits timeoutLimits) throws IOException, TikaException {
        loader = this.getClass().getClassLoader();
        boolean ok = false;
        ProcessBuilder builder = new ProcessBuilder();
        List<String> command = new ArrayList<>();
        command.addAll(java);
        // the temp folder of this process, through the environment if the command
        // line would change it
        command.addAll(ChildProcessArgs.tempDirArgs(System.getProperty("java.io.tmpdir"), builder.environment()));
        command.add("-cp");
        String dirString = tikaDir.toAbsolutePath().toString();
        if (!dirString.endsWith("/")) {
            dirString += "/*";
        } else {
            dirString += "/";
        }
        if (pluginDir != null) {
            dirString += SystemUtils.IS_OS_WINDOWS ? ";" : ":";
            dirString += pluginDir.toAbsolutePath().toString();
            dirString += "/*";
        }
        dirString = ProcessUtils.escapeCommandLine(dirString);
        command.add(dirString);
        command.add(ForkServer.class.getName());
        command.add(Long.toString(timeoutLimits.getPulseMS()));
        command.add(Long.toString(timeoutLimits.getParseTimeoutMS()));
        command.add(Long.toString(timeoutLimits.getWaitTimeoutMS()));
        builder.command(command);
        // builder.redirectError(ProcessBuilder.Redirect.INHERIT);
        try {
            this.process = builder.start();

            this.output = new DataOutputStream(process.getOutputStream());
            this.input = new DataInputStream(process.getInputStream());
            this.error = process.getErrorStream();
            consumeErrorStream();

            waitForStartBeacon();
            output.writeByte(ForkServer.INIT_PARSER_FACTORY_FACTORY);
            output.flush();
            sendObject(parserFactoryFactory, resources);
            waitForStartBeacon();
            ok = true;
        } catch (Throwable t) {
            t.printStackTrace();
            throw t;
        } finally {
            if (!ok) {
                close();
            }
        }
    }

    private void consumeErrorStream() {
        Thread t = new Thread("ErrorStreamConsumer") {
            public void run() {
                int i = 0;
                byte[] buffer = new byte[8 * 1024];
                while (i != -1) {
                    try {
                        System.err.write(buffer, 0, i);
                        i = error.read(buffer);

                    } catch (IOException e) {
                        e.printStackTrace();
                    }
                }
            }
        };
        t.setDaemon(true);
        t.start();
    }

    private void waitForStartBeacon() throws IOException {
        while (true) {
            int type = input.read();
            if ((byte) type == ForkServer.READY) {
                return;
            } else if ((byte) type == ForkServer.FAILED_TO_START) {
                throw new IOException("Server had a catastrophic initialization failure");
            } else if (type == -1) {
                throw new IOException("EOF while waiting for start beacon");
            } else {
                throw new IOException("Unexpected byte while waiting for start beacon: " + type);
            }
        }
    }

    public synchronized boolean ping() {
        try {
            output.writeByte(ForkServer.PING);
            output.flush();
            while (true) {
                int type = input.read();
                if (type == ForkServer.PING) {
                    return true;
                } else {
                    System.out.println("Ping to ForkServer failed: returned " + type);
                    return false;
                }
            }
        } catch (IOException e) {
            e.printStackTrace();
            return false;
        }
    }

    private static ExecutorService executor = Executors.newCachedThreadPool();

    public Throwable callInBackground(final String method, final Object... args)
            throws IOException, TikaException, InterruptedException {

        Future<Throwable> future = executor.submit(new Callable<Throwable>() {
            @Override
            public Throwable call() throws Exception {
                return clientCall(method, args);
            }
        });
        try {
            return future.get();

        } catch (ExecutionException e) {
            Throwable exception = e.getCause();
            if (exception instanceof IOException) {
                throw (IOException) exception;
            } else if (exception instanceof TikaException) {
                throw (TikaException) exception;
            } else
                throw new RuntimeException("Unexpected error in fork client", exception);
        }

    }

    public Throwable clientCall(String method, Object... args) throws IOException, TikaException {

        filesProcessed++;
        List<ForkResource> r = new ArrayList<>(resources);
        output.writeByte(ForkServer.CALL);
        output.writeUTF(method);
        for (int i = 0; i < args.length; i++) {
            if (args[i] instanceof Metadata)
                metadata = (Metadata) args[i];
        }
        for (int i = 0; i < args.length; i++) {
            sendObject(args[i], r);
        }
        return waitForResponse(r);
    }

    public int getFilesProcessed() {
        return filesProcessed;
    }

    private ContentHandler prevHandler;
    private Metadata metadata;

    /**
     * Serializes the object first into an in-memory buffer and then writes it to
     * the output stream with a preceding size integer.
     *
     * @param object
     *            object to be serialized
     * @param resources
     *            list of fork resources, used when adding proxies
     * @throws IOException
     *             if the object could not be serialized
     */
    private void sendObject(Object object, List<ForkResource> resources) throws IOException, TikaException {
        int n = resources.size();
        if (object instanceof InputStream) {
            resources.add(new InputStreamResource2((InputStream) object));
            object = new InputStreamProxy2(n, (InputStream) object);
        } else if (object instanceof ContentHandler) {
            prevHandler = (ContentHandler) object;
            object = new TeeContentHandler((ContentHandler) object, new UniqueMetadataContentHandler(metadata));
            resources.add(new ContentHandlerResource2((ContentHandler) object));
            object = new ContentHandlerProxy2(n);
        } else if (object instanceof ParseContext) {
            ParseContextProxy contextProxy = new ParseContextProxy();
            contextProxy.set(OCROutputFolder.class, ((ParseContext) object).get(OCROutputFolder.class));
            contextProxy.set(ItemInfo.class, ((ParseContext) object).get(ItemInfo.class));
            contextProxy.set(ComputeThumb.class, ((ParseContext) object).get(ComputeThumb.class));
            contextProxy.set(ParsingTimeout.class, ((ParseContext) object).get(ParsingTimeout.class));
            EmbeddedDocumentExtractor extractor = ((ParseContext) object).get(EmbeddedDocumentExtractor.class);
            if (extractor != null && !(extractor instanceof Serializable)) {
                resources.add(new EmbeddedDocumentExtractorResource(extractor, prevHandler, (ParseContext) object));
                contextProxy.set(EmbeddedDocumentExtractor.class, new EmbeddedDocumentExtractorProxy(n));
            } else
                contextProxy.set(EmbeddedDocumentExtractor.class, extractor);
            object = contextProxy;
        }

        try {
            ForkObjectInputStream.sendObject(object, output);
        } catch (NotSerializableException nse) {
            // Build a more friendly error message for this
            throw new TikaException(
                    "Unable to serialize " + object.getClass().getSimpleName() + " to pass to the Forked Parser", nse);
        }

        waitForResponse(resources);
    }

    public synchronized void close() {
        try {
            if (output != null) {
                output.close();
            }
            if (input != null) {
                // closing the inputStream sometimes hangs with some processes
                // input.close();
            }
        } catch (IOException ignore) {
        }
        if (process != null) {
            process.destroyForcibly();
            try {
                // TIKA-1933
                process.waitFor(10, TimeUnit.SECONDS);
            } catch (InterruptedException e) {

            }
        }
    }

    private Throwable waitForResponse(List<ForkResource> resources) throws IOException, TikaException {
        output.flush();
        while (true) {
            int type = input.read();
            if (type == -1) {
                throw new IOException("Lost connection to a forked server process");
            } else if (type == ForkServer.RESOURCE) {
                ForkResource resource = resources.get(input.readUnsignedByte());
                resource.process(input, output);
            } else if ((byte) type == ForkServer.ERROR) {
                try {
                    return (Throwable) ForkObjectInputStream.readObject(input, loader);
                } catch (ClassNotFoundException e) {
                    throw new TikaException("Unable to deserialize an exception", e);
                }
            } else {
                return null;
            }
        }
    }
}
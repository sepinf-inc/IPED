/*
 * Copyright 2012-2014, Luis Filipe da Cruz Nassif
 *
 * This file is part of Indexador e Processador de Evidências Digitais (IPED).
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

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Map.Entry;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.locks.ReentrantLock;
import java.util.zip.Deflater;

import org.apache.commons.codec.digest.DigestUtils;
import org.apache.commons.compress.compressors.CompressorException;
import org.apache.commons.compress.compressors.gzip.GzipCompressorInputStream;
import org.apache.commons.compress.compressors.gzip.GzipCompressorOutputStream;
import org.apache.commons.compress.compressors.gzip.GzipParameters;
import org.apache.commons.compress.utils.SeekableInMemoryByteChannel;
import org.apache.commons.io.IOUtils;
import org.apache.commons.io.input.CloseShieldInputStream;
import org.apache.commons.lang3.StringUtils;
import org.apache.logging.log4j.Level;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.apache.lucene.analysis.miscellaneous.ASCIIFoldingFilter;
import org.apache.lucene.index.IndexWriter;
import org.apache.lucene.index.SortedDocValues;
import org.apache.lucene.util.BytesRef;
import org.apache.tika.io.TemporaryResources;
import org.apache.tika.io.TikaInputStream;
import org.sqlite.SQLiteConfig;
import org.sqlite.SQLiteConfig.Pragma;
import org.sqlite.SQLiteConfig.SynchronousMode;
import org.sqlite.SQLiteErrorCode;

import iped.configuration.Configurable;
import iped.data.ICaseData;
import iped.data.IHashValue;
import iped.data.IItem;
import iped.engine.CmdLineArgs;
import iped.engine.config.CategoryConfig;
import iped.engine.config.ConfigurationManager;
import iped.engine.config.EnableTaskProperty;
import iped.engine.config.ExportByCategoriesConfig;
import iped.engine.config.ExportByKeywordsConfig;
import iped.engine.config.HashTaskConfig;
import iped.engine.config.HtmlReportTaskConfig;
import iped.engine.core.Worker;
import iped.engine.data.Category;
import iped.engine.data.IPEDSource;
import iped.engine.localization.Messages;
import iped.engine.preview.PreviewConstants;
import iped.engine.preview.PreviewRepository;
import iped.engine.preview.PreviewRepositoryManager;
import iped.engine.task.index.IndexItem;
import iped.engine.util.UIPropertyListenerProvider;
import iped.engine.util.Util;
import iped.exception.IPEDException;
import iped.exception.ZipBombException;
import iped.io.SeekableInputStream;
import iped.parsers.util.EmbeddedDocuments;
import iped.parsers.util.ExportFolder;
import iped.properties.ExtraProperties;
import iped.utils.FileInputStreamFactory;
import iped.utils.HashValue;
import iped.utils.IOUtil;
import iped.utils.LockManager;
import iped.utils.SeekableFileInputStream;
import iped.utils.SeekableInputStreamFactory;

/**
 * Responsável por extrair subitens de containers. Também exporta itens ativos
 * em casos de extração automática de dados ou em casos de extração de itens
 * selecionados após análise.
 */
public class ExportFileTask extends AbstractTask {

    private static final String ENABLE_PARAM = ExportByCategoriesConfig.ENABLE_PARAM;

    private static Logger LOGGER = LogManager.getLogger(ExportFileTask.class);
    private final Level CONSOLE = Level.forName("MSG", 250);

    public static final String EXTRACT_DIR = Messages.getString("ExportFileTask.ExportFolder"); //$NON-NLS-1$
    private static final String SUBITEM_DIR = "subitens"; //$NON-NLS-1$

    private static final String STORAGE_PREFIX = "storage";
    public static final String STORAGE_CON_PREFIX = "storageConnection";
    private static final int MAX_BUFFER_SIZE = 1 << 24;
    private static final int SQLITE_CACHE_SIZE = 1 << 24;

    private static final byte DB_SUFFIX_BITS = 4; // current impl maximum is 8

    private static final String CREATE_TABLE1 = "CREATE TABLE IF NOT EXISTS thumbs(id TEXT PRIMARY KEY, thumb BLOB);";
    private static final String CREATE_TABLE2 = "CREATE TABLE IF NOT EXISTS t1(id TEXT PRIMARY KEY, data BLOB);";

    private static final String INSERT_DATA = "INSERT INTO t1(id, data) VALUES(?,?) ON CONFLICT(id) DO UPDATE SET data=? WHERE data IS NULL;";

    private static final String CHECK_HASH = "SELECT id FROM t1 WHERE id=? AND data IS NOT NULL;";

    private static final String SELECT_IDS_WITH_DATA = "SELECT id FROM t1 WHERE data IS NOT NULL;";

    private static final String CLEAR_DATA = "DELETE FROM t1 WHERE id=?;";

    // maps below are used to track different storages/connections in multicases
    private static HashMap<File, HashMap<Integer, File>> storage = new HashMap<>();
    private static HashMap<File, HashMap<Integer, Connection>> storageCon = new HashMap<>();

    // first disk full error of each output, no more data can be stored after it
    private static final Map<File, IPEDException> storageErrors = new ConcurrentHashMap<>();

    private static AtomicInteger counter = new AtomicInteger();

    private static AtomicBoolean warned = new AtomicBoolean();

    private static ArrayList<IHashValue> noContentHashes = new ArrayList<>();

    public static int subDirCounter = 0;
    private static final AtomicInteger itensExtracted = new AtomicInteger();
    private static File subDir;

    private static boolean computeHash = false;
    private static File extractDir;
    private static ExportFileTask lastInstance = null;
    private static LockManager<String> lockManager;

    private List<String> noContentLabels;
    private ExportByCategoriesConfig exportByCategories;
    private ExportByKeywordsConfig exportByKeywords;
    private CategoryConfig categoryConfig;
    private boolean automaticExportEnabled = false;

    private static synchronized void initLockManager() {
        if (lockManager == null) {
            lockManager = new LockManager<>();
        }
    }

    public static ExportFileTask getLastInstance() {
        return lastInstance;
    }

    public ExportFileTask() {
        ExportFolder.setExportPath(EXTRACT_DIR);
        lastInstance = this;
    }

    public static void incItensExtracted() {
        itensExtracted.incrementAndGet();
    }

    public static int getItensExtracted() {
        return itensExtracted.get();
    }

    private static void setExtractLocation(ICaseData caseData, File output) {
        if (output != null && extractDir == null) {
            if (caseData.containsReport() || new File(output.getParentFile(), EXTRACT_DIR).exists()) {
                extractDir = new File(output.getParentFile(), EXTRACT_DIR);
            } else {
                extractDir = new File(output, SUBITEM_DIR);
            }
        }
        if (storeInSQLite(caseData, output)) {
            if (storageCon.get(output) == null) {
                configureSQLiteStorage(output);
            }
        }
    }

    private static boolean storeInSQLite(ICaseData caseData, File output) {
        HtmlReportTaskConfig htmlReportConfig = ConfigurationManager.get().findObject(HtmlReportTaskConfig.class);
        return !caseData.containsReport() || !htmlReportConfig.isEnabled();
    }

    private boolean storeInSQLite() {
        return storeInSQLite(this.caseData, this.output);
    }

    public static Connection getSQLiteStorageCon(File output, byte[] hash) {
        if (storageCon.get(output) == null) {
            configureSQLiteStorage(output);
        }
        int dbSuffix = getStorageSuffix(hash);
        return storageCon.get(output).get(dbSuffix);
    }

    private static int getStorageSuffix(byte[] hash) {
        return (hash[0] & 0xFF) >> (8 - DB_SUFFIX_BITS);
    }

    private static Connection getSQLiteStorageCon(File db) {
        File output = db.getParentFile().getParentFile();
        if (storageCon.get(output) == null) {
            configureSQLiteStorage(output);
        }
        int dbSuffix = Integer
                .valueOf(db.getName().substring(STORAGE_PREFIX.length() + 1, db.getName().indexOf(".db")));
        return storageCon.get(output).get(dbSuffix);
    }

    private static synchronized void configureSQLiteStorage(File output) {
        if (storageCon.get(output) != null) {
            return;
        }
        HashMap<Integer, Connection> tempStorageCon = new HashMap<>();
        HashMap<Integer, File> tempStorage = new HashMap<>();
        for (int i = 0; i < Math.pow(2, DB_SUFFIX_BITS); i++) {
            String storageName = STORAGE_PREFIX + "-" + i + ".db";
            File db = new File(output, STORAGE_PREFIX + File.separator + storageName);
            db.getParentFile().mkdir();
            tempStorage.put(i, db);
            try {
                Connection con = getSQLiteConnection(db);
                try (Statement stmt = con.createStatement()) {
                    stmt.executeUpdate(CREATE_TABLE1);
                }
                try (Statement stmt = con.createStatement()) {
                    stmt.executeUpdate(CREATE_TABLE2);
                }
                tempStorageCon.put(i, con);

            } catch (SQLException e) {
                throw new RuntimeException(e);
            }
        }
        storageErrors.remove(output);
        storage.put(output, tempStorage);
        storageCon.put(output, tempStorageCon);
    }

    private static Connection getSQLiteConnection(File storage) throws SQLException {
        SQLiteConfig config = new SQLiteConfig();
        config.setSynchronous(SynchronousMode.NORMAL);
        config.setPragma(Pragma.JOURNAL_MODE, "TRUNCATE");
        config.setPragma(Pragma.CACHE_SIZE, "-" + SQLITE_CACHE_SIZE / 1024);
        config.setBusyTimeout(3600000);
        Connection conn = config.createConnection("jdbc:sqlite:" + storage.getAbsolutePath());
        conn.setAutoCommit(false);
        return conn;
    }

    /**
     * SQLite rolls back the whole transaction when the disk is full, including the
     * creation of the tables if it was not committed yet. So the items stored since
     * the last commit are lost, the next operations fail with misleading errors, like
     * "no such table", and the next commit fails. Aborts the processing now, with the
     * real cause, instead of in the next commit.
     * 
     * @param worker
     *            notified because parsers can catch the exception, may be null.
     * @throws IPEDException
     *             if the error was caused by a full disk, now or before.
     */
    static void checkStorageFull(SQLException e, File output, Worker worker) {
        if ((e.getErrorCode() & 0xFF) == SQLiteErrorCode.SQLITE_FULL.code) {
            IPEDException error = new IPEDException("Not enough space for the storages on " + output.getAbsolutePath(), e);
            if (storageErrors.putIfAbsent(output, error) == null) {
                LOGGER.error(error.getMessage(), e);
            }
        }
        IPEDException error = storageErrors.get(output);
        if (error != null) {
            if (worker != null && worker.exception == null) {
                worker.exception = error;
            }
            throw error;
        }
    }

    private static synchronized File getSubDir(File extractDir) {
        if (subDirCounter % 1000 == 0) {
            subDir = new File(extractDir, Integer.toString(subDirCounter / 1000));
        }
        subDirCounter++;
        return subDir;
    }

    public boolean isAutomaticExportEnabled() {
        return automaticExportEnabled && (exportByCategories.hasCategoryToExport() || exportByKeywords.isEnabled());
    }

    private boolean isToBeExtracted(IItem evidence) {

        for (String catName : evidence.getCategorySet()) {
            Category category = categoryConfig.getCategoryFromName(catName);
            while (category != null && category.getName() != null) {
                if (exportByCategories.isToExportCategory(category.getName())) {
                    return true;
                }
                category = category.getParent();
            }
        }
        return false;
    }

    public void process(IItem evidence) {

        // Exporta arquivo no caso de extração automatica ou no caso de relatório do
        // iped
        if ((caseData.isIpedReport() && evidence.isToAddToCase())
                || (!evidence.isSubItem() && isAutomaticExportEnabled() && (isToBeExtracted(evidence) || evidence.isToExtract()))) {

            evidence.setToExtract(true);
            if (doNotExport(evidence)) {
                evidence.setTempAttribute(IndexItem.IGNORE_CONTENT_REF, "true");

            } else {
                extract(evidence);
            }

            incItensExtracted();

            if (caseData.isIpedReport()) {
                ReentrantLock lock = null;
                if (StringUtils.isNotBlank(evidence.getHash())) {
                    lock = lockManager.getLock(evidence.getHash());
                    lock.lock();
                }
                try {
                    copyViewFile(evidence);

                } finally {
                    if (lock != null) {
                        lock.unlock();
                    }
                }
            }
        }

        // Renomeia subitem caso deva ser exportado
        if (!caseData.isIpedReport() && evidence.isSubItem()
                && (evidence.isToExtract() || isToBeExtracted(evidence) || !isAutomaticExportEnabled())) {

            evidence.setToExtract(true);
            if (!doNotExport(evidence)) {
                renameToHash(evidence);
            } else {
                // clear path to be not indexed, continuing to point to File for processing,
                // this also makes subitems without 'export' property to be deleted later
                evidence.setTempAttribute(IndexItem.IGNORE_CONTENT_REF, "true");

                // store references to -nocontent items to be deleted from sqlite storages
                IHashValue hashValue = evidence.getHashValue();
                if (hashValue != null) {
                    synchronized (noContentHashes) {
                        noContentHashes.add(hashValue);
                    }
                }
            }
            incItensExtracted();
        }

        if (isAutomaticExportEnabled() && !evidence.isToExtract()) {
            evidence.setAddToCase(false);
        }

    }

    private boolean doNotExport(IItem evidence) {
        if (noContentLabels == null) {
            CmdLineArgs args = (CmdLineArgs) caseData.getCaseObject(CmdLineArgs.class.getName());
            noContentLabels = args.getNocontent();
            if (noContentLabels == null) {
                noContentLabels = Collections.emptyList();
            }
        }
        if (noContentLabels.isEmpty())
            return false;
        Collection<String> evidenceLabels = evidence.getLabels().isEmpty() ? evidence.getCategorySet()
                : evidence.getLabels();
        for (String label : evidenceLabels) {
            boolean isNoContent = false;
            for (String noContentLabel : noContentLabels) {
                if (noContentLabel.equalsIgnoreCase("all") || label.equalsIgnoreCase(noContentLabel)) {
                    isNoContent = true;
                    break;
                }
            }
            if (!isNoContent)
                return false;
        }
        return true;
    }

    public void extract(IItem evidence) {
        InputStream is = null;
        try {
            is = evidence.getBufferedInputStream();
            extractFile(is, evidence, null);

        } catch (IOException e) {
            LOGGER.warn("{} Error exporting {} \t{}", Thread.currentThread().getName(), evidence.getPath(), //$NON-NLS-1$
                    e.toString());

        } finally {
            IOUtil.closeQuietly(is);
        }
    }

    private void copyViewFile(IItem evidence) {
        HtmlReportTaskConfig htmlReportConfig = ConfigurationManager.get().findObject(HtmlReportTaskConfig.class);
        File viewFile = evidence.getViewFile();
        if (viewFile != null) {
            if (htmlReportConfig.isEnabled()) {

                // viewFile -> viewFile
                String viewName = viewFile.getName();
                Path destFile = Paths
                        .get(output.getAbsolutePath(), PreviewConstants.VIEW_FOLDER_NAME, String.valueOf(viewName.charAt(0)),
                                String.valueOf(viewName.charAt(1)), viewName);
                if (viewFile.equals(destFile.toFile()) || Files.exists(destFile)) {
                    return;
                }
                Path tmpFile = null;
                try {
                    Files.createDirectories(destFile.getParent());
                    tmpFile =  Files.createTempFile(destFile.getParent(), "viewFile", ".tmp");
                    IOUtil.copyFileToPath(viewFile.toPath(), tmpFile);
                    Files.move(tmpFile, destFile, StandardCopyOption.REPLACE_EXISTING);
                    evidence.setHasPreview(false);
                    evidence.setViewFile(destFile.toFile());
                } catch (IOException e) {
                    LOGGER.warn("Error copying viewFile -> viewFile: {}", evidence);
                    LOGGER.warn("", e);
                } finally {
                    if (tmpFile != null) {
                        try {
                            Files.deleteIfExists(tmpFile);
                        } catch (IOException e) {
                            LOGGER.warn("Error deleting tmpFile", e);
                        }
                    }
                }
            } else {

                // viewFile -> previewRepository
                try {
                    PreviewRepository destRepo = PreviewRepositoryManager.get(output);
                    if (destRepo.previewExists(evidence)) {
                        return;
                    }
                    try (InputStream viewFileStream = Files.newInputStream(viewFile.toPath())) {
                        PreviewRepositoryManager.get(output).storeRawPreview(evidence, viewFileStream);
                        evidence.setHasPreview(true);
                        evidence.setViewFile(null);
                    }
                } catch (IOException | SQLException e) {
                    LOGGER.warn("Error copying viewFile -> previewRepository: {}", evidence);
                    LOGGER.warn("", e);
                }
            }
        } else if (evidence.hasPreview()) {
            if (htmlReportConfig.isEnabled() && StringUtils.isNotBlank(evidence.getHash())) {

                // previewRepository -> viewFile
                try {
                    Path destFile = Util
                            .getFileFromHash(new File(output, PreviewConstants.VIEW_FOLDER_NAME), evidence.getHash(), evidence.getPreviewExt())
                            .toPath();
                    if (Files.exists(destFile)) {
                        return;
                    }
                    PreviewRepository srcRepo = PreviewRepositoryManager.get(evidence.getPreviewBaseFolder());
                    srcRepo.consumePreview(evidence, inputStream -> {
                        Files.createDirectories(destFile.getParent());
                        Path tmpFile = null;
                        try {
                            tmpFile =  Files.createTempFile(destFile.getParent(), "viewFile", ".tmp");
                            // the stream is closed by the repository
                            IOUtil.copyInputStreamToPath(CloseShieldInputStream.wrap(inputStream), tmpFile);
                            Files.move(tmpFile, destFile, StandardCopyOption.REPLACE_EXISTING);
                            evidence.setHasPreview(false);
                            evidence.setViewFile(destFile.toFile());
                        } finally {
                            if (tmpFile != null) {
                                try {
                                    Files.deleteIfExists(tmpFile);
                                } catch (IOException e) {
                                    LOGGER.warn("Error deleting tmpFile", e);
                                }
                            }
                        }
                    });
                } catch (IOException | SQLException e) {
                    LOGGER.warn("Error copying previewRepository -> viewFile: {}", evidence);
                    LOGGER.warn("", e);
                }
            } else {
                // previewRepository -> previewRepository
                try {
                    PreviewRepository destRepo = PreviewRepositoryManager.get(output);
                    if (destRepo.previewExists(evidence)) {
                        return;
                    }
                    PreviewRepository srcRepo = PreviewRepositoryManager.get(evidence.getPreviewBaseFolder());
                    srcRepo.consumePreview(evidence, false, inputStream -> { // consume without decompress
                        destRepo.storeCompressedPreview(evidence, inputStream);
                        // evidence.setHasPreview(true); -- already set
                        // evidence.setViewFile(null); -- already set
                    });
                } catch (IOException | SQLException e) {
                    LOGGER.warn("Error copying previewRepository -> previewRepository: {}", evidence);
                    LOGGER.warn("", e);
                }
            }
        }
    }

    private File getHashFile(String hash, String ext) {
        String path = hash.charAt(0) + "/" + hash.charAt(1) + "/" + Util.getValidFilename(hash + ext); //$NON-NLS-1$ //$NON-NLS-2$
        if (extractDir == null) {
            setExtractLocation(caseData, output);
        }
        return new File(extractDir, path);
    }

    public void renameToHash(IItem evidence) {

        String hash = evidence.getHash();
        if (hash != null && !hash.isEmpty() && IOUtil.hasFile(evidence)) {
            File file = IOUtil.getFile(evidence);
            String ext = evidence.getType();
            if (evidence.getLength() == null || evidence.getLength() == 0) {
                ext = "";
            }
            if (!ext.isEmpty()) {
                ext = convertCharsToASCII(ext);
                ext = "." + Util.removeNonLatin1Chars(ext);
            }

            File hashFile = getHashFile(hash, ext);
            if (!hashFile.getParentFile().exists()) {
                hashFile.getParentFile().mkdirs();
            }
            ReentrantLock hashLock = lockManager.getLock(hash);
            hashLock.lock();
            try {
                if (!hashFile.exists()) {
                    try {
                        Files.move(file.toPath(), hashFile.toPath());
                        changeTargetFile(evidence, hashFile);

                    } catch (IOException e) {
                        // falha ao renomear pode ter sido causada por outra thread
                        // criando arquivo com mesmo hash entre as 2 chamadas acima
                        if (hashFile.exists()) {
                            changeTargetFile(evidence, hashFile);
                            if (!IOUtil.deleteFile(file)) {
                                LOGGER.warn("{} Error deleting {}", Thread.currentThread().getName(), //$NON-NLS-1$
                                        file.getAbsolutePath());
                            }
                        } else {
                            LOGGER.warn("{} Error renaming to hash: {}", Thread.currentThread().getName(), //$NON-NLS-1$
                                    file.getAbsolutePath());
                            e.printStackTrace();
                        }
                    }

                } else {
                    changeTargetFile(evidence, hashFile);
                    // exported files are read-only, see changeTargetFile()
                    if (!file.equals(hashFile) && !IOUtil.deleteFile(file)) {
                        LOGGER.warn("{} Error Deleting {}", Thread.currentThread().getName(), file.getAbsolutePath()); //$NON-NLS-1$
                    }
                }
            } finally {
                hashLock.unlock();
            }

        }

    }

    private void changeTargetFile(IItem evidence, File file) {
        String relativePath = Util.getRelativePath(output, file);
        evidence.setIdInDataSource(relativePath);
        evidence.setInputStreamFactory(new FileInputStreamFactory(output.getParentFile().toPath()));
        evidence.setFileOffset(-1);
        file.setReadOnly();
    }

    private boolean isMarkSupportedInputStreamEmpty(InputStream inputStream) {
        inputStream.mark(1);
        try {
            if (inputStream.read() == -1) {
                return true;
            }
        } catch (Exception e) {
            // ignore even runtime exceptions
        } finally {
            try {
                inputStream.reset();
            } catch (IOException e) {
                e.printStackTrace();
            }
        }
        return false;
    }

    private static final String convertCharsToASCII(String str) {
        char[] input = str.toCharArray();
        char[] output = new char[input.length * 4];
        int length = ASCIIFoldingFilter.foldToASCII(input, 0, output, 0, input.length);
        return new String(output, 0, length);
    }

    public void extractFile(InputStream inputStream, IItem evidence, Long parentSize) throws IOException {

        String hash = null;
        File outputFile = null;
        ReentrantLock hashLock = new ReentrantLock();

        String ext = ""; //$NON-NLS-1$
        if (evidence.getType() != null) {
            ext = evidence.getType();
        }
        if (!ext.isEmpty()) {
            if (!inputStream.markSupported()) {
                inputStream = new BufferedInputStream(inputStream);
            }
            if (isMarkSupportedInputStreamEmpty(inputStream)) {
                ext = "";
            }
        }
        if (!ext.isEmpty()) {
            ext = convertCharsToASCII(ext);
            ext = "." + Util.removeNonLatin1Chars(ext);
        }

        if (extractDir == null) {
            setExtractLocation(caseData, output);
        }

        if (!computeHash) {
            outputFile = new File(getSubDir(extractDir), Util.getValidFilename(counter.getAndIncrement() + ext));
        } else if ((hash = evidence.getHash()) != null && !hash.isEmpty()) {
            outputFile = getHashFile(hash, ext);
            hashLock = lockManager.getLock(hash);

        } else {
            outputFile = new File(extractDir, Util.getValidFilename("0" + counter.getAndIncrement() + ext)); //$NON-NLS-1$
        }

        boolean fileExists = false;

        hashLock.lock();
        try {
            if (hash == null || !(fileExists = outputFile.exists())) {
                BufferedOutputStream bos = null;
                try (TemporaryResources tmp = new TemporaryResources()) {

                    TikaInputStream tis = TikaInputStream.get(inputStream, tmp, null);
                    InputStream poiInputStream = EmbeddedDocuments.getPOIFSInputStream(tis);
                    inputStream = poiInputStream != null ? poiInputStream : tis;

                    long total = 0;
                    int i = 0;
                    while (i != -1 && !Thread.currentThread().isInterrupted()) {
                        ByteArrayOutputStream baos = new ByteArrayOutputStream();
                        Exception exception = null;
                        try {
                            byte[] buf = new byte[8 * 1024];
                            while (baos.size() <= MAX_BUFFER_SIZE - buf.length && (i = inputStream.read(buf)) != -1) {
                                baos.write(buf, 0, i);
                            }
                        } catch (Exception e) {
                            // catch exceptions here to extract some content, even runtime exceptions
                            exception = e;
                        }
                        if (exception != null && total == 0 && baos.size() == 0) {
                            // nothing was read: the size is unknown, not zero
                            throw exception;
                        }
                        if ((i == -1 || exception != null) && storeInSQLite() && total == 0 && evidence.getMetadata().get(ExtraProperties.EXTRACTED_FILE) == null) {
                            if (baos.size() == 0) {
                                evidence.setLength(0L);
                            } else {
                                byte[] buf = baos.toByteArray();
                                baos = null;
                                insertIntoStorage(evidence, buf, buf.length);
                            }
                        } else {
                            if (bos == null) {
                                if (!outputFile.getParentFile().exists()) {
                                    outputFile.getParentFile().mkdirs();
                                }
                                // a read-only file using id as name may exist, could be a subitem left behind
                                // by a previous interrupted processing, see #721
                                if (outputFile.exists()) {
                                    outputFile.setWritable(true);
                                }
                                bos = new BufferedOutputStream(Files.newOutputStream(outputFile.toPath()));
                                fileExists = true;
                            }
                            bos.write(baos.toByteArray());
                            total += baos.size();
                        }

                        if (exception != null)
                            throw exception;

                        if (ZipBombException.isZipBomb(parentSize, total)) {
                            throw new ZipBombException("Potential zip bomb while extracting subitem!"); //$NON-NLS-1$
                        }

                    }

                    // must catch generic Exception because of Runtime exceptions while extracting
                    // corrupted subitems
                } catch (Exception e) {
                    if (e == storageErrors.get(output))
                        throw (IPEDException) e;
                    if (e instanceof IOException && IOUtil.isDiskFull((IOException) e))
                        LOGGER.error("Error exporting {}\t{}", evidence.getPath(), "No space left on output disk!"); //$NON-NLS-1$ //$NON-NLS-2$
                    else
                        LOGGER.warn("Error exporting {}\t{}", evidence.getPath(), e.toString()); //$NON-NLS-1$

                    LOGGER.debug("", e);

                } finally {
                    if (bos != null) {
                        bos.close();
                    }
                }
            }
        } finally {
            hashLock.unlock();
        }

        if (fileExists) {
            changeTargetFile(evidence, outputFile);
            if (evidence.isSubItem()) {
                evidence.setLength(outputFile.length());
            }
        }

    }

    public void insertIntoStorage(IItem evidence, byte[] buf, int len)
            throws InterruptedException, IOException, SQLException, CompressorException {
        byte[] hash = null;
        String hashString = (String) evidence.getExtraAttribute(HashTask.HASH.MD5.toString());
        if (hashString != null) {
            hash = new HashValue(hashString).getBytes();
        } else {
            hash = DigestUtils.md5(new ByteArrayInputStream(buf, 0, len));
        }
        int k = getStorageSuffix(hash);
        boolean alreadyInDB = false;
        String id = hashString != null ? hashString : new HashValue(hash).toString();
        if (storageCon.get(output) == null) {
            configureSQLiteStorage(output);
        }
        try (PreparedStatement ps = storageCon.get(output).get(k).prepareStatement(CHECK_HASH)) {
            ps.setString(1, id);
            ResultSet rs = ps.executeQuery();
            if (rs.next()) {
                alreadyInDB = true;
            }
        } catch (SQLException e) {
            checkStorageFull(e, output, worker);
            throw e;
        }
        if (!alreadyInDB) {
            try (PreparedStatement ps = storageCon.get(output).get(k).prepareStatement(INSERT_DATA)) {
                ps.setString(1, id);
                ByteArrayOutputStream baos = new ByteArrayOutputStream();
                OutputStream gzippedOut = new GzipCompressorOutputStream(baos, getGzipParams());
                // OutputStream gzippedOut = new LZ4BlockOutputStream(baos);
                gzippedOut.write(buf, 0, len);
                gzippedOut.close();
                byte[] bytes = baos.toByteArray();
                baos = null;
                ps.setBytes(2, bytes);
                ps.setBytes(3, bytes);
                ps.executeUpdate();
            } catch (SQLException e) {
                checkStorageFull(e, output, worker);
                throw e;
            }
        }
        evidence.setIdInDataSource(id);
        evidence.setInputStreamFactory(
                new SQLiteInputStreamFactory(storage.get(output).get(k).toPath(), storageCon.get(output).get(k)));
        evidence.setFileOffset(-1);
        evidence.setLength((long) len);
    }

    private GzipParameters getGzipParams() {
        GzipParameters compression = new GzipParameters();
        compression.setCompressionLevel(Deflater.BEST_SPEED);
        return compression;
    }

    public static class SQLiteInputStreamFactory extends SeekableInputStreamFactory {

        private static final String SELECT_DATA = "SELECT data FROM t1 WHERE id=?;";

        private Connection conn;

        public SQLiteInputStreamFactory(Path datasource) {
            super(datasource.toUri());
        }

        public SQLiteInputStreamFactory(Path datasource, Connection conn) {
            super(datasource.toUri());
            this.conn = conn;
        }

        @Override
        public boolean checkIfDataSourceExists() {
            // do nothing, it will always be into case folder
            // and files which content was not exported to report will not trigger a dialog
            // asking for datasource path
            return false;
        }

        @Override
        public SeekableInputStream getSeekableInputStream(String identifier) throws IOException {
            try {
                byte[] bytes = null;
                if (conn == null || conn.isClosed()) {
                    conn = getSQLiteStorageCon(Paths.get(getDataSourceURI()).toFile());
                }
                try (PreparedStatement ps = conn.prepareStatement(SELECT_DATA)) {
                    ps.setString(1, identifier);
                    try (ResultSet rs = ps.executeQuery()) {
                        if (rs.next()) {
                            bytes = rs.getBytes(1);
                        }
                    }
                }
                InputStream gzippedIn = new GzipCompressorInputStream(new ByteArrayInputStream(bytes));
                // gzippedIn = new LZ4BlockInputStream(new ByteArrayInputStream(bytes));
                bytes = IOUtils.toByteArray(gzippedIn);
                gzippedIn.close();
                return new SeekableFileInputStream(new SeekableInMemoryByteChannel(bytes));

            } catch (Exception e) {
                e.printStackTrace();
                throw new IOException(e);
            }
        }

    }

    @Override
    public List<Configurable<?>> getConfigurables() {
        return Arrays.asList(new EnableTaskProperty(ENABLE_PARAM), new ExportByCategoriesConfig(),
                new ExportByKeywordsConfig());
    }

    @Override
    public void init(ConfigurationManager configurationManager) throws Exception {

        automaticExportEnabled = configurationManager.getEnableTaskProperty(ENABLE_PARAM);
        exportByCategories = configurationManager.findObject(ExportByCategoriesConfig.class);
        exportByKeywords = configurationManager.findObject(ExportByKeywordsConfig.class);
        categoryConfig = configurationManager.findObject(CategoryConfig.class);

        if (automaticExportEnabled && !exportByCategories.hasCategoryToExport() && !exportByKeywords.isEnabled()) {
            throw new IPEDException("Inconsistent configuration: " + ENABLE_PARAM + "=true but " + ExportByCategoriesConfig.CONFIG_FILE + "/" + ExportByKeywordsConfig.CONFIG_FILE + " not configured!");
        }
        if (!automaticExportEnabled && (exportByCategories.hasCategoryToExport() || exportByKeywords.isEnabled()) && !warned.getAndSet(true)) {
            LOGGER.log(CONSOLE, ExportByCategoriesConfig.CONFIG_FILE + "/" + ExportByKeywordsConfig.CONFIG_FILE + " configured but {}=false, files won't be exported. Is your configuration OK?", ENABLE_PARAM);
        }

        if (isAutomaticExportEnabled()) {
            caseData.setContainsReport(true);
        }

        HashTaskConfig hashConfig = configurationManager.findObject(HashTaskConfig.class);
        if (hashConfig.isEnabled()) {
            computeHash = true;
        }

        itensExtracted.set(0);
        subDirCounter = 0;

        initLockManager();
    }

    @Override
    public void finish() throws Exception {
        if (storageCon.get(output) != null) {
            for (Entry<Integer, Connection> entry : storageCon.get(output).entrySet()) {
                Connection con = entry.getValue();
                if (con != null && !con.isClosed() && !con.getAutoCommit()) {
                    con.commit();
                    con.close();
                    LOGGER.info("Closed connection to storage " + entry.getKey());
                }
            }
            storageCon.remove(output);
        }
    }

    public static void commitStorage(File output) throws SQLException {
        IPEDException error = storageErrors.get(output);
        if (error != null) {
            throw error;
        }
        if (storageCon.get(output) != null) {
            for (Connection con : storageCon.get(output).values()) {
                if (con != null && !con.isClosed() && !con.getAutoCommit()) {
                    con.commit();
                }
            }
        }
    }

    public static void deleteIgnoredItemData(ICaseData caseData, File output) throws Exception {
        deleteIgnoredItemData(caseData, output, false, null);
    }

    public static void deleteIgnoredItemData(ICaseData caseData, File output, boolean removingEvidence,
            IndexWriter writer) throws Exception {
        if (!removingEvidence && (caseData.isIpedReport() || !caseData.containsReport())) {
            return;
        }
        if (removingEvidence) {
            setExtractLocation(caseData, output);
        }
        try (IPEDSource ipedCase = new IPEDSource(output.getParentFile(), writer)) {
            if (extractDir != null && extractDir.exists()) {
                SortedDocValues sdv = ipedCase.getAtomicReader().getSortedDocValues(IndexItem.ID_IN_SOURCE);
                UIPropertyListenerProvider.getInstance().firePropertyChange("mensagem", "",
                        Messages.getString("ExportFileTask.DeletingData1"));
                Integer deleted = deleteIgnoredSubitemsFromFS(sdv, output.getParentFile().toPath(), extractDir);
                UIPropertyListenerProvider.getInstance().firePropertyChange("mensagem", "",
                        Messages.getString("ExportFileTask.DeletedData1").replace("{}", deleted.toString()));
            }
            if (storage.get(output) != null && !storage.get(output).isEmpty()) {
                UIPropertyListenerProvider.getInstance().firePropertyChange("mensagem", "",
                        Messages.getString("ExportFileTask.DeletingData2"));
                Integer deleted = deleteIgnoredSubitemsFromStorage(ipedCase, output);
                UIPropertyListenerProvider.getInstance().firePropertyChange("mensagem", "",
                        Messages.getString("ExportFileTask.DeletedData2").replace("{}", deleted.toString()));
            }
        }
    }

    private static int deleteIgnoredSubitemsFromFS(SortedDocValues sdv, Path root, File file) throws IOException {
        int deleted = 0;
        if (file.isDirectory()) {
            File[] files = file.listFiles();
            for (File f : files) {
                deleted += deleteIgnoredSubitemsFromFS(sdv, root, f);
            }
        } else {
            String exportPath = root.relativize(file.toPath()).toString();
            if (sdv == null || sdv.lookupTerm(new BytesRef(exportPath)) < 0) {
                // exported files are read-only, see changeTargetFile()
                if (IOUtil.deleteFile(file)) {
                    deleted++;
                }
            }
        }
        return deleted;
    }

    private static int deleteIgnoredSubitemsFromStorage(IPEDSource ipedCase, File output) throws SQLException {
        final AtomicInteger deleted = new AtomicInteger();
        ArrayList<Future<?>> futures = new ArrayList<>();
        ExecutorService executor = Executors.newFixedThreadPool(4);
        // connections were closed in finish(), open them again
        configureSQLiteStorage(output);
        Collections.sort(noContentHashes);
        for (Entry<Integer, Connection> entry : storageCon.get(output).entrySet()) {
            Integer storage = entry.getKey();
            Connection con = entry.getValue();
            futures.add(executor.submit(new Runnable() {
                @Override
                public void run() {
                    try (PreparedStatement ps = con.prepareStatement(SELECT_IDS_WITH_DATA);
                            PreparedStatement ps2 = con.prepareStatement(CLEAR_DATA);
                            Statement ps3 = con.createStatement()) {
                        LOGGER.info("Deleting data from storage {}", storage);
                        SortedDocValues sdv = ipedCase.getAtomicReader().getSortedDocValues(IndexItem.ID_IN_SOURCE);
                        ResultSet rs = ps.executeQuery();
                        while (rs.next()) {
                            String id = rs.getString(1);
                            if (sdv == null || sdv.lookupTerm(new BytesRef(id)) < 0
                                    || Collections.binarySearch(noContentHashes, new HashValue(id)) >= 0) {
                                ps2.setString(1, id);
                                ps2.executeUpdate();
                                deleted.incrementAndGet();
                            }
                        }
                        con.commit();
                        con.setAutoCommit(true);
                        LOGGER.info("Running VACUUM on storage {}", storage);
                        ps3.executeUpdate("VACUUM");
                        LOGGER.info("Closing storage {}", storage);
                        con.close();
                    } catch (SQLException | IOException e1) {
                        throw new RuntimeException(e1);
                    }
                }
            }));
        }
        for (Future<?> future : futures) {
            try {
                future.get();
            } catch (InterruptedException | ExecutionException e) {
                LOGGER.error("Error deleting data from storage.", e);
            }
        }
        return deleted.intValue();
    }

}

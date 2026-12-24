package iped.engine.config;

import java.io.Externalizable;
import java.io.IOException;
import java.io.InvalidClassException;
import java.io.ObjectInput;
import java.io.ObjectOutput;
import java.io.Serializable;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import org.apache.commons.lang3.tuple.Pair;

import iped.engine.localization.Messages;
import iped.engine.util.Util;
import iped.exception.IPEDException;
import iped.utils.SizeParser;

public class RegexTaskConfig extends AbstractTaskConfig<Pair<Boolean, List<iped.engine.config.RegexTaskConfig.RegexEntry>>> implements Externalizable {

    private static final long serialVersionUID = 4L;

    private static final String CONFIG_FILE = "RegexConfig.txt"; //$NON-NLS-1$
    private static final String ENABLE_PARAM = "enableRegexSearch"; //$NON-NLS-1$
    private static final String FORMAT_MATCHES = "formatRegexMatches"; //$NON-NLS-1$
    private static final String CONVERT_TO_LOWERCASE = "convertMatchesToLowerCase"; //$NON-NLS-1$

    private boolean formatRegexMatches;
    private boolean convertMatchesToLowerCase = true;
    private List<RegexEntry> regexList = new ArrayList<>();

    public boolean isFormatRegexMatches() {
        return formatRegexMatches;
    }

    public boolean isConvertMatchesToLowerCase() {
        return convertMatchesToLowerCase;
    }

    public List<RegexEntry> getRegexList() {
        return regexList;
    }

    public static class RegexEntry implements Serializable {

        private static final long serialVersionUID = -3493962168817933193L;

        private String regexName;
        private int prefix, suffix;
        private boolean ignoreCase;
        private boolean leadingBoundary, trailingBoundary;
        private String regex;

        public String getRegexName() {
            return regexName;
        }

        public int getPrefix() {
            return prefix;
        }

        public int getSuffix() {
            return suffix;
        }

        public boolean isIgnoreCase() {
            return ignoreCase;
        }

        public boolean hasLeadingBoundary() {
            return leadingBoundary;
        }

        public boolean hasTrailingBoundary() {
            return trailingBoundary;
        }

        public String getRegex() {
            return regex;
        }

        @Override
        public String toString() {
            StringBuilder sb = new StringBuilder();
            sb.append("regexName=").append(regexName).append(",");
            sb.append("prefix=").append(prefix).append(",");
            sb.append("suffix=").append(suffix).append(",");
            sb.append("ignoreCase=").append(ignoreCase).append(",");
            sb.append("regex=").append(regex);
            return sb.toString();
        }
    }

    public static final String replace(String s) {
        return s.replace("\\t", "\t") //$NON-NLS-1$ //$NON-NLS-2$
                .replace("\\r", "\r") //$NON-NLS-1$ //$NON-NLS-2$
                .replace("\\n", "\n") //$NON-NLS-1$ //$NON-NLS-2$
                .replace("\\f", "\f") //$NON-NLS-1$ //$NON-NLS-2$
                .replace("\\s", "[ \t\r\n\f]") //$NON-NLS-1$ //$NON-NLS-2$
                .replace("\\S", "[^ \t\r\n\f]") //$NON-NLS-1$ //$NON-NLS-2$
                .replace("\\d", "[0-9]") //$NON-NLS-1$ //$NON-NLS-2$
                .replace("\\D", "[^0-9]")
                .replace("\\w", "[0-9a-zA-Z_]") //$NON-NLS-1$ //$NON-NLS-2$
                .replace("\\W", "[^0-9a-zA-Z_]"); //$NON-NLS-1$ //$NON-NLS-2$
    }

    private void replaceWordBoundaries(RegexEntry entry) {
        if (entry.regex.startsWith("\\b")) {
            entry.regex = "[^0-9a-zA-Z_]" + entry.regex.substring(2);
            entry.prefix++;
            entry.leadingBoundary = true;
        }
        if (entry.regex.endsWith("\\b")) {
            entry.regex = entry.regex.substring(0, entry.regex.length() - 2) + "[^0-9a-zA-Z_]";
            entry.suffix++;
            entry.trailingBoundary = true;
        }
    }

    @Override
    public Pair<Boolean, List<RegexEntry>> getConfiguration() {
        return Pair.of(formatRegexMatches, regexList);
    }

    @Override
    public void setConfiguration(Pair<Boolean, List<RegexEntry>> config) {
        formatRegexMatches = config.getLeft();
        regexList = config.getRight();
    }

    @Override
    public String getTaskEnableProperty() {
        return ENABLE_PARAM;
    }

    @Override
    public String getTaskConfigFileName() {
        return CONFIG_FILE;
    }

    @Override
    public void processTaskConfig(Path resource) throws IOException {

        String content = Util.readUTF8Content(resource.toFile());
        for (String line : content.split("\n")) { //$NON-NLS-1$
            line = line.trim();
            if (line.startsWith("#") || line.isEmpty()) //$NON-NLS-1$
                continue;
            else {
                String[] values = line.split("=", 2);
                if (values.length < 2) {
                    throw new IPEDException(Messages.getString("RegexTask.SeparatorNotFound.1") + " " + CONFIG_FILE
                            + " " + Messages.getString("RegexTask.SeparatorNotFound.2") + " " + line);
                }
                String name = values[0].trim();
                if (name.equals(FORMAT_MATCHES)) {
                    formatRegexMatches = Boolean.valueOf(values[1].trim());
                    continue;
                }
                if (name.equals(CONVERT_TO_LOWERCASE)) {
                    convertMatchesToLowerCase = Boolean.valueOf(values[1].trim());
                    continue;
                }
                String[] params = name.split(","); //$NON-NLS-1$
                RegexEntry entry = new RegexEntry();
                entry.regexName = params[0].trim();
                entry.ignoreCase = params.length > 1 ? Boolean.valueOf(params[1].trim()) : true;
                entry.prefix = params.length > 2 ? SizeParser.parseInt(params[2]) : 0;
                entry.suffix = params.length > 3 ? SizeParser.parseInt(params[3]) : 0;
                entry.regex = replace(values[1].trim());
                replaceWordBoundaries(entry);

                // To handle profiles, it is necessary to replace an existing entry with the
                // same name (see #2942).
                boolean found = false;
                for (int i = 0; i < regexList.size(); i++) {
                    RegexEntry prev = regexList.get(i);
                    if (prev.getRegexName().equals(entry.regexName)) {
                        // Replace existing entry
                        regexList.set(i, entry);
                        found = true;
                        break;
                    }
                }
                if (!found) {
                    regexList.add(entry);
                }
            }
        }

    }

    @Override
    public void readExternal(ObjectInput in) throws IOException, ClassNotFoundException {
        long l = in.readLong();
        if (l != serialVersionUID) {
            throw new InvalidClassException("SerialVersionUID not supported: " + l);
        }
        formatRegexMatches = in.readBoolean();
        convertMatchesToLowerCase = in.readBoolean();
        int size = in.readInt();
        regexList = new ArrayList<>();
        for (int i = 0; i < size; i++) {
            RegexEntry e = new RegexEntry();
            e.regexName = in.readUTF();
            e.prefix = in.readInt();
            e.suffix = in.readInt();
            e.ignoreCase = in.readBoolean();
            e.leadingBoundary = in.readBoolean();
            e.trailingBoundary = in.readBoolean();
            e.regex = in.readUTF();
            regexList.add(e);
        }
    }

    @Override
    public void writeExternal(ObjectOutput out) throws IOException {
        out.writeLong(serialVersionUID);
        out.writeBoolean(formatRegexMatches);
        out.writeBoolean(convertMatchesToLowerCase);
        out.writeInt(regexList.size());
        for (RegexEntry e : regexList) {
            out.writeUTF(e.regexName);
            out.writeInt(e.prefix);
            out.writeInt(e.suffix);
            out.writeBoolean(e.ignoreCase);
            out.writeBoolean(e.leadingBoundary);
            out.writeBoolean(e.trailingBoundary);
            out.writeUTF(e.regex);
        }
    }

}

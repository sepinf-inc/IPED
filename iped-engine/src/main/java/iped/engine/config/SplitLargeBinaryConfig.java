package iped.engine.config;

import java.io.IOException;
import java.nio.file.DirectoryStream.Filter;
import java.nio.file.Path;

import iped.utils.UTF8Properties;

public class SplitLargeBinaryConfig extends AbstractPropertiesConfigurable {

    private static final long serialVersionUID = 1L;

    private static final String CONF_FILE = "SplitLargeBinaryConfig.txt";

    private long minItemSizeToFragment = 100 * 1024 * 1024;
    private int itemFragmentSize = 10 * 1024 * 1024;
    private int fragmentOverlapSize = 1024;

    public long getMinItemSizeToFragment() {
        return minItemSizeToFragment;
    }

    public int getItemFragmentSize() {
        return itemFragmentSize;
    }

    public int getFragmentOverlapSize() {
        return fragmentOverlapSize;
    }

    @Override
    public void processProperties(UTF8Properties properties) {
        minItemSizeToFragment = properties.getLongProperty("minItemSizeToFragment", minItemSizeToFragment);
        itemFragmentSize = properties.getIntProperty("itemFragmentSize", itemFragmentSize);
        fragmentOverlapSize = properties.getIntProperty("fragmentOverlapSize", fragmentOverlapSize);
    }

    @Override
    public Filter<Path> getResourceLookupFilter() {
        return new Filter<Path>() {
            @Override
            public boolean accept(Path entry) throws IOException {
                return entry.endsWith(CONF_FILE);
            }
        };
    }

}

package iped.app.ui;

import java.io.IOException;

import iped.engine.data.IPEDMultiSource;
import iped.engine.search.HashDuplicatesFilter;
import iped.engine.search.MultiSearchResult;
import iped.search.IMultiSearchResult;

public class DynamicDuplicateFilter {

    private static IPEDMultiSource ipedCase;

    public DynamicDuplicateFilter(IPEDMultiSource ipedSource) {
        if (ipedCase != ipedSource) {
            ipedCase = ipedSource;
        }
    }

    public MultiSearchResult filter(IMultiSearchResult result) throws IOException {
        return HashDuplicatesFilter.filter(ipedCase, result);
    }

}

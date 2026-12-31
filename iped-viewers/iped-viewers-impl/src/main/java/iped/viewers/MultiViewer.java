package iped.viewers;

import java.awt.CardLayout;
import java.awt.Dimension;
import java.lang.reflect.InvocationTargetException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.function.Consumer;

import javax.swing.JPanel;
import javax.swing.SwingUtilities;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import iped.io.IStreamSource;
import iped.viewers.api.AbstractViewer;
import iped.viewers.localization.Messages;
import iped.viewers.search.CenterTopLayoutManager;
import iped.viewers.search.HitsUpdater;
import iped.viewers.search.SearchEvent;
import iped.viewers.search.SearchListener;
import iped.viewers.search.SearchPanel;

public class MultiViewer extends AbstractViewer {

    private static final Logger LOGGER = LoggerFactory.getLogger(MultiViewer.class);

    private JPanel cardViewer = new JPanel(new CardLayout());
    private ArrayList<AbstractViewer> viewerList = new ArrayList<AbstractViewer>();
    private AbstractViewer currentViewer;
    private SearchPanel searchPanel;

    public MultiViewer() {
        super(new CenterTopLayoutManager());
        searchPanel = new SearchPanel();
        searchPanel.setPreferredSize(new Dimension(240, 28));
        searchPanel.setVisible(false);
        getPanel().add(searchPanel, CenterTopLayoutManager.TOP);
        getPanel().add(cardViewer, CenterTopLayoutManager.CENTER);
        HitsUpdater hitsUpdater = new HitsUpdater() {
            @Override
            public void updateHits(int currHit, int totHits) {
                searchPanel.setHits(currHit, totHits);
            }
        };
        searchPanel.addSearchListener(new SearchListener() {
            @Override
            public void stateChanged(SearchEvent e) {
                if (currentViewer != null) {
                    if (e.getType() == SearchEvent.termChange) {
                        currentViewer.searchInViewer(searchPanel.getText(), hitsUpdater);
                    } else if (e.getType() == SearchEvent.nextHit) {
                        currentViewer.scrollToNextHit(true, true, hitsUpdater);
                    } else if (e.getType() == SearchEvent.prevHit) {
                        currentViewer.scrollToNextHit(false, true, hitsUpdater);
                    }
                }
            }
        });
    }

    @Override
    public String getName() {
        return Messages.getString("MultiViewer.TabName");
    }

    public void addViewer(final AbstractViewer viewer) {
        viewerList.add(viewer);
        cardViewer.add(viewer.getPanel(), viewer.getName());
        if (viewer instanceof ImageViewer) {
            ((ImageViewer) viewer).setFilterListener(this::setFilters);
        } else if (viewer instanceof VideoViewer) {
            ((VideoViewer) viewer).setFilterListener(this::setFilters);
        }
    }

    public void removeViewer(final AbstractViewer viewer) {
        try {
            SwingUtilities.invokeAndWait(new Runnable() {
                @Override
                public void run() {
                    viewerList.remove(viewer);
                    cardViewer.remove(viewer.getPanel());
                }
            });
        } catch (InvocationTargetException | InterruptedException e) {
            throw new RuntimeException(e);
        }
    }

    @Override
    public boolean isSupportedType(String contentType) {
        return getSupportedViewer(contentType) != null;
    }

    /**
     * @return if items of a type must be loaded instead of their previews.
     */
    public boolean needsOriginal(String contentType) {
        AbstractViewer viewer = contentType == null ? null : getSupportedViewer(contentType);
        return viewer != null && viewer.needsOriginal();
    }

    private AbstractViewer getSupportedViewer(String contentType) {
        AbstractViewer result = null;
        for (AbstractViewer viewer : viewerList) {
            if (viewer.isSupportedType(contentType, true)) {
                result = viewer;
            }
        }
        return result;
    }

    private void clear() {
        for (AbstractViewer viewer : viewerList) {
            viewer.loadFile(null);
        }
    }

    @Override
    public void init() {
        for (AbstractViewer viewer : viewerList) {
            viewer.init();
        }
    }

    @Override
    public void dispose() {
        for (AbstractViewer viewer : viewerList) {
            viewer.dispose();
        }
    }

    @Override
    public void loadFile(IStreamSource content, Set<String> highlightTerms) {
        loadFile(content, null, highlightTerms);
    }

    @Override
    public void loadFile(IStreamSource content, String contentType, Set<String> highlightTerms) {

        searchPanel.setVisible(false);
        if (content == null) {
            clear();
            return;
        }

        currentViewer = getSupportedViewer(contentType);
        if (currentViewer != null) {
            SwingUtilities.invokeLater(new Runnable() {
                @Override
                public void run() {
                    CardLayout layout = (CardLayout) cardViewer.getLayout();
                    layout.show(cardViewer, currentViewer.getName());
                }
            });
            currentViewer.loadFile(content, contentType, highlightTerms);
        }

        for (AbstractViewer viewer : viewerList) {
            if (viewer != currentViewer) {
                viewer.loadFile(null);
            }
        }

    }

    @Override
    public void scrollToNextHit(boolean forward) {
        if (currentViewer != null) {
            currentViewer.scrollToNextHit(forward);
        }
    }

    @Override
    public int getHitsSupported() {
        if (currentViewer != null) {
            return currentViewer.getHitsSupported();
        }
        return -1;
    }

    @Override
    public int getToolbarSupported() {
        int ret = 0;
        if (currentViewer != null) {
            int val = currentViewer.getToolbarSupported();
            if (val > ret) {
                ret = val;
            }
        }
        return ret;
    }

    @Override
    public boolean isToolbarVisible() {
        if (currentViewer != null) {
            return currentViewer.isToolbarVisible();
        }
        return false;
    }

    @Override
    public boolean isSearchSupported() {
        if (currentViewer != null) {
            return currentViewer.isSearchSupported();
        }
        return false;
    }

    @Override
    public void setToolbarVisible(boolean isVisible) {
        if (currentViewer != null) {
            currentViewer.setToolbarVisible(isVisible);
        }
    }

    @Override
    public void copyScreen() {
        if (currentViewer != null) {
            currentViewer.copyScreen();
        }
    }

    public AbstractViewer getCurrentViewer() {
        return currentViewer;
    }

    public void setBlurFilter(boolean enableBlur) {
        setFilter(viewer -> viewer.setBlurFilter(enableBlur), viewer -> viewer.setBlurFilter(enableBlur));
    }

    public void setGrayFilter(boolean enableGray) {
        setFilter(viewer -> viewer.setGrayFilter(enableGray), viewer -> viewer.setGrayFilter(enableGray));
    }

    /**
     * The user changed the filters in one of the viewers: they hold for all.
     */
    private void setFilters(boolean gray, boolean blur) {
        setFilter(viewer -> viewer.setFilters(gray, blur), viewer -> viewer.setFilters(gray, blur));
    }

    /**
     * Sets a filter in all the viewers of images and videos, also if one of them
     * fails.
     */
    private void setFilter(Consumer<ImageViewer> images, Consumer<VideoViewer> videos) {
        for (AbstractViewer viewer : viewerList) {
            try {
                if (viewer instanceof ImageViewer) {
                    images.accept((ImageViewer) viewer);
                } else if (viewer instanceof VideoViewer) {
                    videos.accept((VideoViewer) viewer);
                }
            } catch (RuntimeException | OutOfMemoryError e) {
                LOGGER.warn("Error setting a filter in the viewer " + viewer.getName(), e);
            }
        }
    }

    /**
     * @return if the last audio or video played, in any player, is the one being
     *         shown here, now paused or not.
     */
    public boolean isLastPlayed() {
        return currentViewer instanceof VideoViewer && ((VideoViewer) currentViewer).isLastPlayed()
                || currentViewer instanceof AudioViewer && ((AudioViewer) currentViewer).isLastPlayed();
    }

    /**
     * Plays the audio or video being shown, or pauses it.
     *
     * @return false if something else is being shown.
     */
    public boolean togglePlay() {
        if (currentViewer instanceof VideoViewer) {
            ((VideoViewer) currentViewer).togglePlay();
            return true;
        }
        if (currentViewer instanceof AudioViewer) {
            ((AudioViewer) currentViewer).togglePlay();
            return true;
        }
        return false;
    }

    /**
     * Plays an item of audio or video from its start, now if it is shown, else
     * when it is loaded in its viewer, if it is the next one.
     */
    public void playFromStart(IStreamSource content) {
        for (AbstractViewer viewer : viewerList) {
            if (viewer instanceof VideoViewer) {
                ((VideoViewer) viewer).playFromStart(content);
            } else if (viewer instanceof AudioViewer) {
                ((AudioViewer) viewer).playFromStart(content);
            }
        }
    }

    public void searchInViewer() {
        searchPanel.setVisible(!searchPanel.isVisible());
    }

    public List<AbstractViewer> getViewerList() {
        return Collections.unmodifiableList(viewerList);
    }
}

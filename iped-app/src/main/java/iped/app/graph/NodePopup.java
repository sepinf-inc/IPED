package iped.app.graph;

import javax.swing.JMenuItem;
import javax.swing.event.PopupMenuEvent;
import javax.swing.event.PopupMenuListener;


import iped.app.ui.AppPopupMenu;
import iped.app.ui.Messages;

public class NodePopup extends AppPopupMenu implements PopupMenuListener {

    private static final long serialVersionUID = 1421878293257791515L;

    private JMenuItem expandItem;
    private JMenuItem expandConfigurationItem;
    private JMenuItem connectItem;
    private JMenuItem findPathsItem;
    private JMenuItem removeItem;

    private AppGraphAnalytics app;

    public NodePopup(AppGraphAnalytics appGraphAnalytics) {
        super();
        this.app = appGraphAnalytics;
        createItems(appGraphAnalytics);
    }

    public NodePopup(String label, AppGraphAnalytics appGraphAnalytics) {
        super(label);
        createItems(appGraphAnalytics);
    }

    private void createItems(AppGraphAnalytics app) {
        this.addPopupMenuListener(this);

        expandItem = new JMenuItem(new ExpandSelectedAction(app));
        expandItem.setText(Messages.getString("GraphAnalysis.Expand"));

        expandConfigurationItem = new JMenuItem(new ExpandConfigurationAction(app));
        expandConfigurationItem.setText(Messages.getString("GraphAnalysis.ExpandConfiguration"));

        connectItem = new JMenuItem(new ConnectSelectedAction(app));
        connectItem.setText(Messages.getString("GraphAnalysis.FindConnectios"));

        findPathsItem = new JMenuItem(new FindPathsAction(app));
        findPathsItem.setText(Messages.getString("GraphAnalysis.FindPaths"));

        removeItem = new JMenuItem(new RemoveSelectedAction(app));
        removeItem.setText(Messages.getString("GraphAnalysis.Remove"));

        add(expandItem);
        add(expandConfigurationItem);
        add(connectItem);
        add(findPathsItem);

        addSeparator();

        add(removeItem);
    }

    @Override
    public void popupMenuWillBecomeVisible(PopupMenuEvent e) {
        int numSelected = this.app.getNumSelected();
        boolean multipleSelected = numSelected > 1;

        this.connectItem.setEnabled(multipleSelected);
        this.findPathsItem.setEnabled(multipleSelected);
    }

    @Override
    public void popupMenuWillBecomeInvisible(PopupMenuEvent e) {

    }

    @Override
    public void popupMenuCanceled(PopupMenuEvent e) {

    }

}

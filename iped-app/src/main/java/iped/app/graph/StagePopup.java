package iped.app.graph;

import javax.swing.JMenuItem;

import iped.app.ui.AppPopupMenu;
import iped.app.ui.Messages;

public class StagePopup extends AppPopupMenu {

    private static final long serialVersionUID = 1421878293257791515L;

    private JMenuItem selectAll;

    public StagePopup(AppGraphAnalytics appGraphAnalytics) {
        super();
        createItems(appGraphAnalytics);
    }

    public StagePopup(String label, AppGraphAnalytics appGraphAnalytics) {
        super(label);
        createItems(appGraphAnalytics);
    }

    private void createItems(AppGraphAnalytics app) {
        selectAll = new JMenuItem(new SelectAllAction(app));
        selectAll.setText(Messages.getString("GraphAnalysis.SelectAll"));
        add(selectAll);
    }

}

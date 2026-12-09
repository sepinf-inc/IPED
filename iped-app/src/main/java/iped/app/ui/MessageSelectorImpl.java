package iped.app.ui;

import iped.app.ui.ViewerController.ChatContext;
import iped.data.IItemId;
import iped.viewers.api.MessageSelector;

public class MessageSelectorImpl implements MessageSelector {
    @Override
    public void selectMessage(String messageId, boolean selected) {
        IItemId itemId = getItemId();
        if (itemId != null) {
            App.get().appCase.getMultiBookmarks().setChatMessageSelected(selected, itemId, messageId);
            App.get().appCase.getMultiBookmarks().saveState();
        }
    }

    @Override
    public boolean isMessageSelected(String messageId) {
        IItemId itemId = getItemId();
        if (itemId != null) {
            return App.get().appCase.getMultiBookmarks().isChatMessageSelected(itemId, messageId);
        }
        return false;
    }

    private IItemId getItemId() {
        // a message or attachment may be shown in its chat, which then owns the selection
        ChatContext chatContext = App.get().getViewerController().getShownChatContext();
        int docId = chatContext != null ? chatContext.chatLuceneId : App.get().getLastSelectedDoc();
        if (docId >= 0) {
            return App.get().appCase.getItemId(docId);
        }
        return null;
    }
}

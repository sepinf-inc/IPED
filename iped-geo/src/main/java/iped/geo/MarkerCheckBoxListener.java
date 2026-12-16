package iped.geo;

public interface MarkerCheckBoxListener {

    public void onClicked(String mid, boolean checked);

    default void onClicked(String[] mids, boolean checked) {
        for (String mid : mids) {
            onClicked(mid, checked);
        }
    }

}

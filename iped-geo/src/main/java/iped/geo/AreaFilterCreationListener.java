package iped.geo;

public interface AreaFilterCreationListener {

    void createBoundsAreaFilter(double minLatitude, double minLongitude, double maxLatitude, double maxLongitude);

    void createRadiusAreaFilter(double latitude, double longitude, double radiusMeters);
}

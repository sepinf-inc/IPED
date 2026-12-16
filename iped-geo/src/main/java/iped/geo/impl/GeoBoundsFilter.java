package iped.geo.impl;

import iped.viewers.api.AbstractFilter;

import java.util.UUID;

import org.apache.lucene.document.LatLonPoint;
import org.apache.lucene.search.BooleanClause;
import org.apache.lucene.search.BooleanQuery;
import org.apache.lucene.search.Query;

import iped.properties.ExtraProperties;
import iped.viewers.api.IQueryFilter;

public final class GeoBoundsFilter extends AbstractFilter implements IQueryFilter {

    private final String id = UUID.randomUUID().toString();
    private final double minLatitude;
    private final double minLongitude;
    private final double maxLatitude;
    private final double maxLongitude;
    private final Query query;

    public GeoBoundsFilter(double minLatitude, double minLongitude, double maxLatitude, double maxLongitude) {
        if (!Double.isFinite(minLatitude) || !Double.isFinite(minLongitude)
                || !Double.isFinite(maxLatitude) || !Double.isFinite(maxLongitude)
                || minLatitude < -90 || maxLatitude > 90 || minLatitude >= maxLatitude
                || minLongitude < -180 || minLongitude > 180
                || maxLongitude < -180 || maxLongitude > 180 || minLongitude == maxLongitude) {
            throw new IllegalArgumentException("Invalid geographic bounds");
        }
        this.minLatitude = minLatitude;
        this.minLongitude = minLongitude;
        this.maxLatitude = maxLatitude;
        this.maxLongitude = maxLongitude;

        if (minLongitude < maxLongitude) {
            query = LatLonPoint.newBoxQuery(ExtraProperties.LOCATIONS, minLatitude, maxLatitude,
                    minLongitude, maxLongitude);
        } else {
            BooleanQuery.Builder queryBuilder = new BooleanQuery.Builder();
            queryBuilder.add(LatLonPoint.newBoxQuery(ExtraProperties.LOCATIONS, minLatitude, maxLatitude,
                    minLongitude, 180), BooleanClause.Occur.SHOULD);
            queryBuilder.add(LatLonPoint.newBoxQuery(ExtraProperties.LOCATIONS, minLatitude, maxLatitude,
                    -180, maxLongitude), BooleanClause.Occur.SHOULD);
            queryBuilder.setMinimumNumberShouldMatch(1);
            query = queryBuilder.build();
        }
    }

    public double getMinLatitude() {
        return minLatitude;
    }

    public double getMinLongitude() {
        return minLongitude;
    }

    public double getMaxLatitude() {
        return maxLatitude;
    }

    public double getMaxLongitude() {
        return maxLongitude;
    }

    @Override
    public Query getQuery() {
        return query;
    }

    @Override
    public String toString() {
        return String.format(java.util.Locale.ROOT, "Area %.5f, %.5f - %.5f, %.5f",
                minLatitude, minLongitude, maxLatitude, maxLongitude);
    }

    @Override
    public int hashCode() {
        return id.hashCode();
    }

    @Override
    public boolean equals(Object other) {
        return other instanceof GeoBoundsFilter && id.equals(((GeoBoundsFilter) other).id);
    }
}

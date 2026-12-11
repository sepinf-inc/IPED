/*
 * Copyright 2015-2015, Fabio Melo Pfeifer
 * 
 * This file is part of Indexador e Processador de Evidencias Digitais (IPED).
 *
 * IPED is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * IPED is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with IPED.  If not, see <http://www.gnu.org/licenses/>.
 */
package iped.parsers.shareaza;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

/**
 * @author Fabio Melo Pfeifer <pfeifer.fmp@pf.gov.br>
 */
class MatchFile extends ShareazaEntity {

    private final List<QueryHit> hits = new ArrayList<>();
    private long size;
    private String sSize;
    private String sha1;
    private String tiger;
    private String ed2k;
    private String bth;
    private String md5;
    private boolean busy;
    private boolean push;
    private boolean stable;
    private long speed;
    private String sSpeed;
    private boolean expanded;
    private boolean existing;
    private boolean download;
    private boolean onevalid;
    private int nPreview;
    private String preview;
    private long total;
    /* private byte[] time; */

    public MatchFile() {
        super("MATCH FILE");
    }

    @Override
    public void read(MFCParser ar, int version) throws IOException {
        if (version >= 10) {
            size = ar.readLong();
        } else {
            size = ar.readUInt();
        }

        sSize = ar.readString();
        sha1 = ar.readHash(20);
        tiger = ar.readHash(24);
        ed2k = ar.readHash(16);
        if (version >= 13) {
            bth = ar.readHash(20, "base32");
            md5 = ar.readHash(16);
        }

        busy = ar.readBool();
        push = ar.readBool();
        stable = ar.readBool();
        speed = ar.readUInt();
        sSpeed = ar.readString();
        expanded = ar.readBool();
        existing = ar.readBool();
        download = ar.readBool();
        onevalid = ar.readBool();
        nPreview = ar.readCount();
        if (nPreview > 0) {
            byte[] bytes = ar.readBytes(nPreview);
            preview = Util.encodeBase64(bytes);
        }
        total = ar.readCount();
        for (int i = 0; i < total; i++) {
            QueryHit hit = new QueryHit();
            hit.read(ar, version);
            hits.add(hit);
        }
        if (version >= 14) {
            /* time = */
            ar.readBytes(12);
        }
    }

    @Override
    protected void writeImpl(ShareazaOutputGenerator f) {
        f.out("Size: %d (%s)", size, sSize);
        f.out("SHA1: " + sha1);
        f.out("Tiger: " + tiger);
        f.out("ED2K: " + ed2k);
        f.out("BTH: " + bth);
        f.out("MD5: " + md5);
        f.out("Busy: " + busy);
        f.out("Push: " + push);
        f.out("Stable: " + stable);
        f.out("Speed: %d (%s)", speed, sSpeed);
        f.out("Expanded: " + expanded);
        f.out("Existing: " + existing);
        f.out("Download: " + download);
        f.out("One Valid: " + onevalid);
        f.out("Preview Size: " + nPreview);
        f.out("Preview: " + preview);
        f.out("Total Hits: " + total);
        for (QueryHit h : hits) {
            h.write(f);
        }
        f.out("Time: ##TODO: decode CTime struct");
    }

}

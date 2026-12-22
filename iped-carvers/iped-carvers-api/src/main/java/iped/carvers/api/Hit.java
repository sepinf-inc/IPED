package iped.carvers.api;

public class Hit {

    Signature sig;
    long off;

    public Hit(Signature sig, long off) {
        this.sig = sig;
        this.off = off;
    }

    public long getOffset() {
        return off;
    }

    public Signature getSignature() {
        return sig;
    }

    @Override
    public boolean equals(Object obj) {
        if (obj instanceof Hit) {
            Hit hit = (Hit) obj;
            return (hit.off == this.off)
                    && (this.sig.getCarverType().getName().equals(hit.getSignature().getCarverType().getName()));
        } else {
            return false;
        }
    }

    @Override
    public int hashCode() {
        final int prime = 31;
        int result = 1;
        result = prime * result + Long.hashCode(off);
        result = prime * result + (sig == null ? 0 : sig.getCarverType().getName().hashCode());
        return result;
    }

    @Override
    public String toString() {
        return super.toString() + "--Offset:" + this.off;
    }
}

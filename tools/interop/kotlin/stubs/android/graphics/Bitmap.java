package android.graphics;

/**
 * Interop-harness stub. LinkEngine only uses a Bitmap's identity (the artwork encoder is a fake
 * that maps each bitmap to wire bytes), so an empty class is enough.
 */
public final class Bitmap {
    public final String label;

    public Bitmap(String label) {
        this.label = label;
    }

    @Override
    public String toString() {
        return "Bitmap(" + label + ")";
    }
}

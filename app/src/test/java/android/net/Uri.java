package android.net;

// The mockable android.jar leaves Uri.EMPTY null. AppUpdate requires a non-null icon.
public final class Uri {
    public static final Uri EMPTY = new Uri();
}

// Build Tools 37.0.0. Run in this directory. The resulting DEX is read as data by the JVM tests.
// work=$(mktemp -d)
// javac -encoding UTF-8 -g:none --release 8 -d "$work" Calls.java
// "$ANDROID_HOME/build-tools/37.0.0/d8" --min-api 26 --release --output "$work" "$work"/fixture/*.class
// cp "$work/classes.dex" calls.dex.fixture
package fixture;

class Api {
  static native void call(int i);
  static native void call(long l);
  static native void accept(String value);
  static native void example(参数 argument);
}

class 参数 {}

class First {
  static void stringOnly() { Api.accept("marker"); }
}

class Second {
  static void callOnly() { Api.call(1); }
}

class Together {
  static int[] use() {
    Api.accept("marker");
    Api.call(1);
    return new int[] {0x71, 0x1a, 0x1b, 0, 1, 2, 3, 4, 5, 6};
  }
  static void unicode() { Api.accept("界\u0000🌐"); }
}

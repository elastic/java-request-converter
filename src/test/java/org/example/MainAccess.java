package org.example;

import java.io.IOException;
import java.io.InputStream;

// Gives the tests in the default package access to Main's package-private helpers.
public final class MainAccess {
    public static String requests(String arg, InputStream stdin) throws IOException {
        return Main.requests(arg, stdin);
    }
}

package org.example;

// Gives the tests in the default package access to RequestConverter's package-private helpers.
public final class RequestConverterAccess {
    public static String textBlockContent(String s) {
        return RequestConverter.textBlockContent(s);
    }
}

/*
 * Licensed to Elasticsearch B.V. under one or more contributor
 * license agreements. See the NOTICE file distributed with
 * this work for additional information regarding copyright
 * ownership. Elasticsearch B.V. licenses this file to you under
 * the Apache License, Version 2.0 (the "License"); you may
 * not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing,
 * software distributed under the License is distributed on an
 * "AS IS" BASIS, WITHOUT WARRANTIES OR CONDITIONS OF ANY
 * KIND, either express or implied.  See the License for the
 * specific language governing permissions and limitations
 * under the License.
 */

package org.example;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;

public class Main {

    // Exit status when the Java client has no method for the endpoint. Any other failure exits with 1.
    static final int UNSUPPORTED_ENDPOINT = 2;

    // First param: request list, or "-" to read it from stdin
    // Second param: boolean complete
    // Third param: elastic server url
    public static void main(String[] args) throws IOException {

        if (args.length == 0) {
            return;
        }
        String requests = requests(args[0], System.in);
        boolean complete = false;
        String elasticUrl = "http://localhost:9200";
        if (args.length > 1) {
            complete = Boolean.parseBoolean(args[1]);
        }
        if (args.length > 2) {
            elasticUrl = args[2];
        }
        RequestConverter converter = new RequestConverter();
        try {
            System.out.println(converter.convertToDsl(requests, complete, elasticUrl));
        } catch (UnsupportedEndpointException e) {
            System.err.println(e.getMessage());
            System.exit(UNSUPPORTED_ENDPOINT);
        }
    }

    // The request list from the first argument, or from stdin as UTF-8 when it is "-". Stdin has no size
    // limit and no dependency on the locale's charset, unlike a command-line argument.
    static String requests(String arg, InputStream stdin) throws IOException {
        return arg.equals("-") ? new String(stdin.readAllBytes(), StandardCharsets.UTF_8) : arg;
    }
}

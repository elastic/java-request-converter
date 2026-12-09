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

import co.elastic.clients.ApiClient;
import co.elastic.clients.elasticsearch.ElasticsearchClient;
import co.elastic.clients.elasticsearch._types.FieldValue;
import co.elastic.clients.elasticsearch._types.RequestBase;
import co.elastic.clients.elasticsearch._types.Time;
import co.elastic.clients.elasticsearch.async_search.SubmitRequest;
import co.elastic.clients.elasticsearch.cat.CatRequestBase;
import co.elastic.clients.elasticsearch.core.SearchRequest;
import co.elastic.clients.elasticsearch.core.MsearchRequest;
import co.elastic.clients.elasticsearch.core.MsearchTemplateRequest;
import co.elastic.clients.elasticsearch.core.UpdateRequest;
import co.elastic.clients.elasticsearch.core.msearch.MultisearchHeader;
import co.elastic.clients.elasticsearch.core.msearch_template.TemplateConfig;
import co.elastic.clients.elasticsearch.core.search.SearchRequestBody;
import co.elastic.clients.elasticsearch.core.bulk.BulkOperation;
import co.elastic.clients.elasticsearch.core.bulk.CreateOperation;
import co.elastic.clients.elasticsearch.core.bulk.DeleteOperation;
import co.elastic.clients.elasticsearch.core.bulk.IndexOperation;
import co.elastic.clients.elasticsearch.core.bulk.UpdateAction;
import co.elastic.clients.elasticsearch.core.bulk.UpdateOperation;
import co.elastic.clients.json.JsonData;
import co.elastic.clients.json.JsonEnum;
import co.elastic.clients.json.JsonpDeserializer;
import co.elastic.clients.json.JsonpMapper;
import co.elastic.clients.json.SimpleJsonpMapper;
import co.elastic.clients.util.ApiTypeHelper;
import co.elastic.clients.util.DateTime;
import co.elastic.clients.util.NamedValue;
import co.elastic.clients.util.Pair;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.json.Json;
import jakarta.json.stream.JsonParser;
import org.apache.commons.text.CaseUtils;
import org.jboss.forge.roaster.Roaster;

import java.beans.Introspector;
import java.io.IOException;
import java.io.StringReader;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.ParameterizedType;
import java.lang.reflect.Type;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.regex.Pattern;
import java.util.Set;
import java.util.function.BiFunction;
import java.util.Stack;
import java.util.StringJoiner;

public class RequestConverter {

    public static final String DEFAULT_CLIENT_NAME = "client";
    // only keeps one string per recursion depth, which is what should not be repeated
    Stack<String> alreadyUsedLambdaNames;

    static boolean complete = false;

    Set<String> imports;
    // Imported classes by simple name, so that a second class with the same name is written qualified.
    Map<String, String> importedClasses;

    public static final String fullExampleClass = """
                import co.elastic.clients.elasticsearch.ElasticsearchClient;
                import java.io.IOException;
        
                public class App {
        
                    public static void main(String[] args) throws IOException {
                        String serverUrl = "%s";
        
                        try (
                            ElasticsearchClient client = ElasticsearchClient.of(e -> e
                                .host(serverUrl)
                                .apiKey(System.getenv("ELASTIC_API_KEY")))) {
        
                        %s
        
                        }
                    }
                }
        """;

    public String convertToDsl(String requests, boolean complete, String elasticsearchUrl) {

        // setting global variables
        this.complete = complete;
        imports = new HashSet<>();
        importedClasses = new HashMap<>();

        // parsing list of separate json requests from the common request-converter
        List<Request> requestList = getJsonData(requests);
        StringJoiner convertionResults = new StringJoiner("\n\n");

        try {
            for (Request request : requestList) {

                String apiName = request.api();
                if (apiName.equals("bulk")) {
                    convertionResults.add(buildBulkIngester(request));
                    continue;
                }
                // understand if direct call (like search) or subclient call (like ingest.put_pipeline)
                String[] apiPath = apiName.split("\\.");

                Optional<Class<?>> javaRequest;
                RequestBase instance = null;
                String clientName = DEFAULT_CLIENT_NAME;
                String methodName;
                if (apiPath.length > 1) {
                    // the first part of the api name is the subclient, the second part is the method to call
                    clientName = snakeToCamel(apiPath[0]);
                    methodName = snakeToCamel(apiPath[1]);

                    // identifying the subclient
                    Class subclient = identifySubClient(clientName, apiName);

                    // identifying the method
                    javaRequest = identifyRequest(methodName, subclient, apiName);
                } else {
                    // direct call, simply identifying the method
                    javaRequest = identifyRequest(snakeToCamel(apiName), ElasticsearchClient.class, apiName);
                    methodName = snakeToCamel(apiName);
                }

                // getting a builder instance of the class
                if (javaRequest.isPresent()) {
                    Class builder = Class.forName(javaRequest.get().getName() + "$Builder");
                    Object builderInstance = builder.getDeclaredConstructor().newInstance();

                    // fill builder with params, query params and the json body
                    // why not calling Class.of(c -> c.withJson(..)) and then fill the parameters later?
                    // because if required parameters are not in the body, request creation fails.
                    fillBuilder(builderInstance, request);

                    Method build = builder.getDeclaredMethod("build");

                    // new instance of the specific request class containing all data
                    instance = (RequestBase) build.invoke(builderInstance);
                }

                convertionResults.add(buildDslString(instance, clientName, methodName, elasticsearchUrl));
            }
        } catch (UnsupportedEndpointException e) {
            throw e;
        } catch (Exception e) {
            throw new RuntimeException(e);
        }

        String finalResult = convertionResults.toString();

        // must write a complete working class
        if (complete) {
            StringJoiner fullClassResult = new StringJoiner("\n\n");
            fullClassResult.add("package org.example;");
            fullClassResult.add(String.join("\n", imports));
            fullClassResult.add(String.format(fullExampleClass, elasticsearchUrl,
                convertionResults));

            finalResult = fullClassResult.toString();
        }

        return Roaster.format(finalResult);
    }

    // The items of an msearch NDJSON body: a header line and a body line for each search.
    static <B, T> List<T> msearchItems(JsonNode lines, JsonpDeserializer<B> bodyDeserializer,
                                       BiFunction<MultisearchHeader, B, T> item) {
        if (!lines.isArray() || lines.size() % 2 != 0) {
            throw new IllegalArgumentException("An msearch body must be pairs of header and body lines");
        }
        List<T> items = new ArrayList<>();
        for (int i = 0; i < lines.size(); i += 2) {
            items.add(item.apply(readJson(lines.get(i), MultisearchHeader._DESERIALIZER),
                readJson(lines.get(i + 1), bodyDeserializer)));
        }
        return items;
    }

    private static <T> T readJson(JsonNode json, JsonpDeserializer<T> deserializer) {
        return deserializer.deserialize(Json.createParser(new StringReader(json.toString())),
            SimpleJsonpMapper.INSTANCE);
    }

    // Bulk requests are written with the bulk ingester, which is how the Java client recommends sending
    // them. The client can't read a bulk body from JSON, so each operation is built from its NDJSON lines.
    private String buildBulkIngester(Request request) throws Exception {
        if ((request.params() != null && !request.params().isEmpty())
            || (request.query() != null && !request.query().isEmpty())) {
            // shortcut: URL parameters would go in the ingester's globalSettings, no example has any yet
            throw new IllegalArgumentException("Bulk requests with URL parameters are not supported yet");
        }
        if (complete) {
            imports.add("import co.elastic.clients.elasticsearch._helpers.bulk.BulkIngester;");
        }
        StringBuilder writer = new StringBuilder("try (BulkIngester<Void> ingester = BulkIngester.of(b -> b.client(")
            .append(DEFAULT_CLIENT_NAME)
            .append("))) {");
        for (BulkOperation operation : bulkOperations(request.body())) {
            alreadyUsedLambdaNames = new Stack<>();
            writer.append("\n");
            indent(writer, 1);
            writer.append("ingester.add(");
            // closes ingester.add( as it closes a field of a request
            buildRecursive(operation, "op", writer, 2, false, false);
            writer.append(";");
        }
        return writer.append("\n}").toString();
    }

    // The operations of a bulk body: an action line, followed by a document line except for delete.
    static List<BulkOperation> bulkOperations(JsonNode body) throws Exception {
        if (body == null || !body.isArray()) {
            throw new IllegalArgumentException("A bulk body must be a list of NDJSON lines");
        }
        List<BulkOperation> operations = new ArrayList<>();
        Iterator<JsonNode> lines = body.iterator();
        while (lines.hasNext()) {
            JsonNode action = lines.next();
            if (!action.isObject() || action.size() != 1) {
                throw new IllegalArgumentException("Invalid bulk action: " + action);
            }
            String type = action.fieldNames().next();
            JsonNode metadata = action.get(type);
            if (!type.equals("delete") && !lines.hasNext()) {
                throw new IllegalArgumentException("Bulk " + type + " action without a document: " + action);
            }
            operations.add(switch (type) {
                case "index" -> {
                    IndexOperation.Builder<JsonData> op = setBulkMetadata(new IndexOperation.Builder<>(), metadata);
                    JsonData document = JsonData.fromJson(lines.next().toString());
                    yield BulkOperation.of(b -> b.index(op.document(document).build()));
                }
                case "create" -> {
                    CreateOperation.Builder<JsonData> op = setBulkMetadata(new CreateOperation.Builder<>(), metadata);
                    JsonData document = JsonData.fromJson(lines.next().toString());
                    yield BulkOperation.of(b -> b.create(op.document(document).build()));
                }
                case "update" -> {
                    UpdateOperation.Builder<JsonData, JsonData> op =
                        setBulkMetadata(new UpdateOperation.Builder<>(), metadata);
                    UpdateAction<JsonData, JsonData> updateAction = readJson(lines.next(),
                        UpdateAction.createUpdateActionDeserializer(JsonData._DESERIALIZER, JsonData._DESERIALIZER));
                    yield BulkOperation.of(b -> b.update(op.action(updateAction).build()));
                }
                case "delete" -> {
                    DeleteOperation.Builder op = setBulkMetadata(new DeleteOperation.Builder(), metadata);
                    yield BulkOperation.of(b -> b.delete(op.build()));
                }
                default -> throw new IllegalArgumentException("Unknown bulk action: " + type);
            });
        }
        return operations;
    }

    // Sets each field of a bulk action, like "_index" or "retry_on_conflict", with the builder's setter.
    static <B> B setBulkMetadata(B builder, JsonNode metadata) throws Exception {
        Iterator<Map.Entry<String, JsonNode>> fields = metadata.fields();
        while (fields.hasNext()) {
            Map.Entry<String, JsonNode> field = fields.next();
            String name = CaseUtils.toCamelCase(field.getKey().replaceFirst("^_", ""), false, '_');
            boolean set = false;
            for (Method setter : builder.getClass().getMethods()) {
                if (setter.getName().equals(name) && setter.getParameterCount() == 1) {
                    Object value = bulkMetadataValue(setter.getParameterTypes()[0], field.getValue());
                    if (value != null) {
                        setter.invoke(builder, value);
                        set = true;
                        break;
                    }
                }
            }
            if (!set) {
                throw new IllegalArgumentException("The Java client has no bulk action field " + field.getKey());
            }
        }
        return builder;
    }

    private static Object bulkMetadataValue(Class<?> type, JsonNode value) {
        if (type == String.class) {
            return value.asText();
        } else if (type == Long.class) {
            return value.asLong();
        } else if (type == Integer.class) {
            return value.asInt();
        } else if (type == Boolean.class) {
            return value.asBoolean();
        } else if (type.isEnum() && JsonEnum.class.isAssignableFrom(type)) {
            return enumConstant(type, value.asText());
        } else if (type == Map.class && value.isObject()) {
            Map<String, String> map = new LinkedHashMap<>();
            value.fields().forEachRemaining(e -> map.put(e.getKey(), e.getValue().asText()));
            return map;
        }
        return null;
    }

    private List<Request> getJsonData(String jsonRequests) {

        ObjectMapper mapper = new ObjectMapper();
        TypeReference<List<Request>> typeRef = new TypeReference<>() {
        };

        try {
            return mapper.readValue(jsonRequests, typeRef);
        } catch (IOException e) {
            throw new RuntimeException("Invalid input data: " + jsonRequests);
        }
    }

    private void fillBuilder(Object builder, Request request) throws NoSuchMethodException,
        InvocationTargetException, IllegalAccessException, ClassNotFoundException {
        if (request.params() != null) {
            for (Map.Entry<String, Object> entry : request.params().entrySet()) {
                try {
                    // directly assigning parameters to builder fields
                    String fieldName = snakeToCamel(entry.getKey());
                    Field field = builder.getClass().getDeclaredField(fieldName);
                    field.setAccessible(true);
                    // case list
                    if (field.getType().isAssignableFrom(List.class)) {
                        fillBuilderList(builder, entry, field);
                    }
                    // case string which is actually a number
                    else if (field.getType().getSuperclass().equals(Number.class) && entry.getValue() instanceof String) {
                        Method parseMethod = field.getType().getMethod("valueOf", String.class);
                        field.set(builder, parseMethod.invoke(field, entry.getValue().toString()));
                    }
                    // enum
                    else if (Arrays.stream(field.getType().getInterfaces()).anyMatch(i -> i.getSimpleName().equals(
                        "JsonEnum"))) {
                        fillBuilderEnum(builder, entry, field);
                    } else {
                        field.set(builder, entry.getValue());
                    }
                } catch (NoSuchFieldException e) {
                    // suppressing this one, could be a query/parameter that the java client does not
                    // support, like "pretty"
                }
            }
        }
        if (request.query() != null) {
            for (Map.Entry<String, Object> entry : request.query().entrySet()) {
                try {
                    // same for query params, but here there can be numbers sent as string, or unions
                    String fieldName = snakeToCamel(entry.getKey());
                    Field field = builder.getClass().getDeclaredField(fieldName);
                    field.setAccessible(true);
                    // case list
                    if (field.getType().isAssignableFrom(List.class)) {
                        fillBuilderList(builder, entry, field);
                    }
                    // case enum
                    else if (Arrays.stream(field.getType().getInterfaces()).anyMatch(i -> i.getSimpleName().equals(
                        "JsonEnum"))) {
                        fillBuilderEnum(builder, entry, field);
                    }
                    // case string which is actually a number
                    else if (field.getType().getSuperclass().equals(Number.class) && entry.getValue() instanceof String) {
                        Method parseMethod = field.getType().getMethod("valueOf", String.class);
                        field.set(builder, parseMethod.invoke(field, entry.getValue().toString()));
                    }
                    // case string which is actually a boolean
                    else if (field.getType().equals(Boolean.class) && entry.getValue() instanceof String) {
                        Method parseMethod = field.getType().getMethod("valueOf", String.class);
                        field.set(builder, parseMethod.invoke(field, entry.getValue().toString()));
                    }
                    // case Time -> time (string with unit)
                    else if (field.getType().equals(Time.class) && entry.getValue() instanceof String) {
                        Time value = Time.of(t -> t.time(entry.getValue().toString()));
                        field.set(builder, value);
                    }
                    // case Time -> offset (int)
                    else if (field.getType().equals(Time.class) && entry.getValue() instanceof Number) {
                        Time value = Time.of(t -> t.offset((Integer) entry.getValue()));
                        field.set(builder, value);
                    }
                    // case union
                    else if (Arrays.stream(field.getType().getInterfaces()).anyMatch(i -> i.getSimpleName().equals(
                        "TaggedUnion"))) {
                        Method deserialize = Arrays.stream(field.getType().getDeclaredMethods())
                            .filter(m -> m.getName().equals("build" + field.getType().getSimpleName() +
                                                            "Deserializer"))
                            .findFirst()
                            .orElseThrow(() -> new RuntimeException("Could not find deserializer method for" +
                                                                    " " +
                                                                    "union: " + fieldName));

                        deserialize.setAccessible(true);
                        JsonpDeserializer deserializer = (JsonpDeserializer) deserialize.invoke(field);

                        Object unionValue =
                            deserializer.deserialize(Json.createParser(new StringReader((String) entry.getValue())), SimpleJsonpMapper.INSTANCE);
                        field.set(builder, unionValue);
                    }
                    // either simple string, or will throw exception
                    else {
                        field.set(builder, entry.getValue());
                    }
                } catch (NoSuchFieldException e) {
                    // suppressing this one, could be a query/parameter that the java client does not
                    // support, like "pretty"
                }
            }
        }
        if (request.body() != null && !request.body().isEmpty()) {
            // msearch bodies are NDJSON, a header line and a body line per search, which the client can't
            // read from JSON: each pair is read into a request item.
            if (builder instanceof MsearchRequest.Builder msearch) {
                msearch.searches(msearchItems(request.body(), SearchRequestBody._DESERIALIZER,
                    (header, body) -> co.elastic.clients.elasticsearch.core.msearch.RequestItem.of(r -> r
                        .header(header).body(body))));
                return;
            }
            if (builder instanceof MsearchTemplateRequest.Builder msearchTemplate) {
                msearchTemplate.searchTemplates(msearchItems(request.body(), TemplateConfig._DESERIALIZER,
                    (header, body) -> co.elastic.clients.elasticsearch.core.msearch_template.RequestItem.of(r -> r
                        .header(header).body(body))));
                return;
            }
            try {
                Method withJson = builder.getClass().getMethod("withJson", JsonParser.class,
                    JsonpMapper.class);
                withJson.invoke(builder, Json.createParser(new StringReader(request.body().toString())),
                    SimpleJsonpMapper.INSTANCE);
            } catch (InvocationTargetException e) {
                throw new RuntimeException("Could not build request body: {" + e.getTargetException() + "}");
            }
        }
    }

    private void fillBuilderEnum(Object builder, Map.Entry<String, Object> entry, Field field) throws IllegalAccessException {
        field.set(builder, enumConstant(field.getType(), entry.getValue().toString()));
    }

    // The enum constant for a value as Elasticsearch writes it: its JSON value or one of its aliases,
    // like "chat_completion" for TaskType.ChatCompletion or "s" for CatAnomalyDetectorColumn.State.
    static Object enumConstant(Class<?> type, String value) {
        for (Object constant : type.getEnumConstants()) {
            JsonEnum e = (JsonEnum) constant;
            if (e.jsonValue().equalsIgnoreCase(value)
                || (e.aliases() != null && Arrays.stream(e.aliases()).anyMatch(value::equalsIgnoreCase))) {
                return constant;
            }
        }
        throw new IllegalArgumentException("No " + type.getSimpleName() + " value: " + value);
    }

    private void fillBuilderList(Object builder, Map.Entry<String, Object> entry, Field field) throws IllegalAccessException, ClassNotFoundException {
        // check if list of enums
        Type type = field.getGenericType();
        if (type instanceof ParameterizedType ptype) {
            Type innerType = ptype.getActualTypeArguments()[0];
            if (Arrays.stream(((Class) innerType).getInterfaces()).anyMatch(i -> i.getSimpleName().equals(
                "JsonEnum"))) {
                Object value = entry.getValue();
                // a list, or a comma separated list in a string
                List<?> values = value instanceof List list ? list : Arrays.asList(value.toString().split(","));
                field.set(builder, values.stream()
                    .map(v -> enumConstant((Class<?>) innerType, v.toString().trim()))
                    .toList());
            } else {
                // check if comma separated list of values
                String[] values = entry.getValue().toString().split(",");
                if (values.length > 1) {
                    field.set(builder, Arrays.asList(values));
                } else {
                    field.set(builder, List.of(entry.getValue()));
                }
            }
        }
    }

    private Optional<Class<?>> identifyRequest(String name, Class client, String apiName) {

        List<Method> methods = Arrays.stream(client.getMethods())
            .filter(m -> m.getName().equals(name))
            .toList();

        if (methods.isEmpty()) {
            throw new UnsupportedEndpointException(apiName);
        }

        // if no request is found, it could be an API like "info" which has no parameter
        return methods.stream()
            .flatMap(m -> Arrays.stream(m.getParameterTypes()))
            .filter(c -> Objects.nonNull(c.getSuperclass()) && (c.getSuperclass().equals(RequestBase.class)
                                                                || c.getSuperclass().equals(CatRequestBase.class)))
            .findFirst();
    }

    private Class identifySubClient(String name, String apiName) {
        Class<?> subClient = Arrays.stream(ElasticsearchClient.class.getMethods())
            .filter(m -> m.getName().equals(name))
            .map(Method::getReturnType)
            .filter(c -> Objects.nonNull(c.getSuperclass()) && c.getSuperclass().equals(ApiClient.class))
            .findFirst()
            .orElseThrow(() -> new UnsupportedEndpointException(apiName));

        return subClient;
    }

    // names in the spec are in snake_case while in the java client they are in camelCase
    private String snakeToCamel(String snake) {
        return CaseUtils.toCamelCase(snake, false, '_');
    }


    private String buildDslString(RequestBase request, String clientName, String methodName,
                                  String elasticsearchUrl) {
        alreadyUsedLambdaNames = new Stack<>();
        StringBuilder writer = new StringBuilder();


        // starting by calling the client
        writer.append(DEFAULT_CLIENT_NAME).append(".");

        // subclient case
        if (!Objects.equals(clientName, DEFAULT_CLIENT_NAME)) {
            writer.append(clientName).append("().");
        }
        writer.append(methodName)
            .append("(");

        // empty body
        if (request == null) {
            writer.append(");");
        } else {
            buildRecursive(request, methodName, writer, 1, false, false);
            if (request instanceof SearchRequest || request instanceof SubmitRequest || request instanceof UpdateRequest) {
                writer.append("\n,Void.class);"); //hardcoded for search and async search
            }
            // single line request, meaning empty body/params, no need to close parenthesis
            else if (!writer.toString().contains("\n")) {
                writer.append(";");
            } else {
                writer.append("\n);");
            }
        }

        // avoiding double newlines (can happen when union of unions happen)
        return writer.toString().replace("\n\n", "\n");

    }

    // recursive method that builds the dsl request by going though all the request fields and subcomponents
    // object: initially the request, then all of its components
    // name: the current field name, will be used to call the constructor and to name the lambda expressions
    // writer: gradually building the dsl request
    // depth: current recursion depth, used for indentation
    // inListOrMap: the indentation style changes whether the builder is inside a List.of or Map.of
    private void buildRecursive(Object object, String name, StringBuilder writer, int depth,
                                boolean inListOrMap, boolean cannotSingleElement) {
        try {
            // "leaf" case for simple data types
            if (handleDataTypes(object, name, writer, depth, inListOrMap, cannotSingleElement)) return;
            generateLambdaCall(writer, name);

            // if class is union, handling its value directly
            if (retrieveAllFields(object).stream().anyMatch(x -> x.getName().contains("_value"))) {
                Field unionValue = object.getClass().getDeclaredField("_value");
                unionValue.setAccessible(true);

                if (unionValue.get(object) != null) {
                    // actually handling the union value
                    handleUnion(writer, object, depth, inListOrMap);
                    // unions can inherit fields outside its value
                    boolean nofields = handleAllFields(object, writer, depth);
                    // to avoid newlines for empty classes like matchAll(m -> m)
                    if (!nofields) {
                        writer.append("\n");
                    }
                    // depth-1 because unions have 2 levels, now closing the main one
                    indent(writer, depth - 1);
                    writer.append(")");
                    return;
                }
                // special case like FunctionScore that accepts no variant
                else {
                    writer.append("\n");
                }
            }
            // handling all the fields in the class
            boolean nofields = handleAllFields(object, writer, depth);
            if (!inListOrMap) {
                // to avoid newlines for empty classes like matchAll(m -> m)
                if (nofields) {
                    writer.append(")");
                } else {
                    // avoid closing bracket if it's the final line
                    // correct final closure handled in buildDslString depending on request class
                    if (depth > 1) {
                        writer.append("\n");
                        // closing bracket after handling all fields of a standard class
                        // like when exiting a union, depth - 1 to close the last level
                        indent(writer, depth - 1);
                        writer.append(")");
                    }
                }
            }
            // going up one level of depth, lambda name is again usable
            alreadyUsedLambdaNames.pop();
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    // loops through every field of a class to analyze them recursively
    private boolean handleAllFields(Object object, StringBuilder writer, int depth) throws IllegalAccessException {
        List<Field> allFields = retrieveAllFields(object);
        // classes with no fields need special indenting
        boolean nofields = true;
        //manually exclude DESERIALIZER, ENDPOINT, serialVersionUID, mapper, isExpNull
        List<Field> fields =
            allFields.stream().filter(x -> !x.getName().contains("_") && !x.getName().contains(
                "serialVersionUID") && !x.getName().contains(
                "mapper") && !x.getName().contains("isExpNull")).toList();

        for (Field field : fields) {
            field.setAccessible(true);
            Object fieldValue = field.get(object);

            if (fieldValue != null && isDefined(fieldValue)) {
                nofields = false;
                writer.append("\n");
                indent(writer, depth);
                writer.append(".")
                    .append(field.getName())
                    .append("(");

                // repeating process with the field value
                buildRecursive(fieldValue, field.getName(), writer, depth + 1, false, false);
            }
        }
        return nofields;
    }

    // indents based on current depth
    private static void indent(StringBuilder writer, int depth) {
        // basic indent if writing the complete class
        if (complete) writer.append("            ");
        for (int i = 0; i < depth; i++) {
            writer.append("    ");
        }
    }

    private static List<Field> retrieveAllFields(Object object) {
        return getAllFields(new ArrayList<>(), object.getClass());
    }

    // recursively getting all fields from parent classes
    public static List<Field> getAllFields(List<Field> fields, Class<?> type) {
        fields.addAll(Arrays.asList(type.getDeclaredFields()));

        if (type.getSuperclass() != null) {
            getAllFields(fields, type.getSuperclass());
        }

        return fields;
    }

    // specific builder for elements inside a list or map
    private void buildFromRequest(Object object, String name, StringBuilder writer, int depth) {
        if (handleDataTypes(object, name, writer, depth, true, false)) return;
        {
            // Build element like Query.of(..)
            String className = object.getClass().getSimpleName();
            String reference = className;
            if (complete) {
                // Two classes with the same name can't both be imported, like the RequestItem of msearch and of
                // msearch_template in one class: the second one is written qualified.
                String fqn = object.getClass().getName();
                String imported = importedClasses.putIfAbsent(className, fqn);
                if (imported == null || imported.equals(fqn)) {
                    imports.add("import " + fqn + ";");
                } else {
                    reference = object.getClass().getCanonicalName();
                }
            }
            // TODO THIS SHOULD BE FIXED IN THE JAVA CLIENT
            if (className.equals("QueryRule")) {
                writer.append(reference)
                    .append(".queryRuleOf(");
            } else if (className.equals("RoleDescriptor")) {
                writer.append(reference)
                    .append(".roleDescriptorOf(");
            }
            else {
                writer.append(reference)
                    .append(".of(");
            }
            buildRecursive(object, Introspector.decapitalize(className), writer, depth + 1, false, false);
        }
    }

    private boolean handleDataTypes(Object object, String name, StringBuilder writer, int depth,
                                    boolean inListOrMap, boolean cannotSingleElement) {
        if (object instanceof FieldValue) {
            handleFieldValue(object, writer, inListOrMap);
            return true;
        }
        if (object instanceof NamedValue) {
            handleNamedValue(object, writer, depth, inListOrMap);
            return true;
        }
        if (object instanceof Pair) {
            handlePair(object, writer, depth, inListOrMap);
            return true;
        }
        if (object instanceof DateTime) {
            handleDateTime(object, writer, depth, inListOrMap);
            return true;
        }
        if (object instanceof JsonData) {
            handleJsonData(object, writer, inListOrMap);
            return true;
        }
        if (object instanceof Boolean || object instanceof Number) {
            handlePrimitive(object, writer, inListOrMap);
            return true;
        }
        if (object instanceof String) {
            // special case: instead of escaping queries,
            // using triple quotes
            if (name.equals("query") || name.equals("arguments")) {
                handleBlockString(object, writer, depth, inListOrMap);
            } else {
                handleString(object, writer, inListOrMap);
            }
            return true;
        }
        if (object instanceof JsonEnum) {
            handleEnumValue(object, writer, inListOrMap);
            return true;
        }
        if (object instanceof List) {
            handleList(writer, object, name, depth, inListOrMap, cannotSingleElement);
            return true;
        }
        if (object instanceof Map) {
            handleMap(writer, object, name, depth, inListOrMap, cannotSingleElement);
            return true;
        }
        return false;
    }

    // generates lambda expressions making sure there are no duplicates
    private void generateLambdaCall(StringBuilder writer, String name) {
        int letters = 1;
        // failsafe in case not enough letters, numbers will be added to name
        int extraLetters = 1;
        String sub = name.substring(0, 1);
        String originalName = name;

        while (alreadyUsedLambdaNames.contains(sub)) {
            if (letters + 1 > originalName.length()) {
                originalName = name.concat(String.valueOf(extraLetters));
                extraLetters++;
            } else {
                letters++;
            }
            sub = originalName.substring(0, letters);
        }

        writer.append(sub)
            .append(" -> ")
            .append(sub);

        alreadyUsedLambdaNames.push(sub);
    }

    private void handlePrimitive(Object prim, StringBuilder writer, boolean inListOrMap) {
        writer.append(prim);
        if (prim instanceof Float) {
            writer.append("F");
        } else if (prim instanceof Double) {
            writer.append("D");
        } else if (prim instanceof Long) {
            writer.append("L");
        }
        if (!inListOrMap) {
            writer.append(")");
        }
    }

    // Queries are written as text blocks to keep them readable. Every line gets the same indent, which
    // the text block strips, and the final `\` keeps it from adding a newline at the end. A text block
    // also strips trailing spaces, so a string with any is written as a plain string instead.
    private void handleBlockString(Object string, StringBuilder writer, int depth, boolean inListOrMap) {
        String text = string.toString();
        if (text.contains("\r") || Pattern.compile("[ \t]$", Pattern.MULTILINE).matcher(text).find()) {
            handleString(text, writer, inListOrMap);
            return;
        }
        writer.append("\"\"\"\n");
        for (String line : text.split("\n", -1)) {
            indent(writer, depth);
            writer.append(textBlockContent(line)).append("\n");
        }
        writer.setLength(writer.length() - 1);
        writer.append("\\\n");
        indent(writer, depth);
        writer.append("\"\"\"");
        if (!inListOrMap) {
            writer.append(")");
        }
    }

    private void handleString(Object string, StringBuilder writer, boolean inListOrMap) {
        writer.append(javaString(string.toString()));
        if (!inListOrMap) {
            writer.append(")");
        }
    }

    // A Java string literal with the value `s`.
    static String javaString(String s) {
        StringBuilder b = new StringBuilder("\"");
        for (char c : s.toCharArray()) {
            switch (c) {
                case '"' -> b.append("\\\"");
                case '\\' -> b.append("\\\\");
                case '\n' -> b.append("\\n");
                case '\r' -> b.append("\\r");
                case '\t' -> b.append("\\t");
                default -> {
                    if (c < 0x20) {
                        b.append(String.format("\\u%04x", (int) c));
                    } else {
                        b.append(c);
                    }
                }
            }
        }
        return b.append('"').toString();
    }

    // Text block content with the value `s`: a backslash or `"""` would otherwise be read as an escape
    // or the end of the block.
    static String textBlockContent(String s) {
        // Escaping the last quote of each """ leaves at most two unescaped quotes in a row, also in runs of four
        // or more quotes, where escaping the first one would leave three.
        return s.replace("\\", "\\\\").replace("\"\"\"", "\"\"\\\"");
    }

    // making whatever is in the value compliant with json by using block quotes
    // if there's quotes in between the string, otherwise just escaping quotes
    private void handleJsonData(Object json, StringBuilder writer, boolean inListOrMap) {
        if (complete) {
            imports.add("import co.elastic.clients.json.JsonData;");
        }
        writer.append("JsonData.fromJson(");
        // there's quotes in between the json
        if (json.toString().split("\"").length > 2) {
            writer.append("\"\"\"\n")
                .append(textBlockContent(json.toString()))
                .append("\n\"\"\"");
        } else {
            writer.append(javaString(json.toString()));
        }
        writer.append(")");
        if (!inListOrMap) {
            writer.append(")");
        }
    }

    // creates new enum from the value, like Operator.And
    private void handleEnumValue(Object enumValue, StringBuilder writer, boolean inListOrMap) {
        if (complete) {
            imports.add("import " + enumValue.getClass().getName() + ";");
        }
        String classname = enumValue.getClass().getSimpleName();
        writer.append(classname)
            .append(".")
            .append(enumValue);
        if (!inListOrMap) {
            writer.append(")");
        }
    }

    // uses the most common way to create a new FieldValue, FieldValue.of(value)
    private void handleFieldValue(Object fieldValue, StringBuilder writer, boolean inListOrMap) {
        if (complete) {
            imports.add("import " + fieldValue.getClass().getName() + ";");
        }
        try {
            Method get = fieldValue.getClass().getMethod("_get");
            get.setAccessible(true);
            Object result = get.invoke(fieldValue);
            if (result == null) {
                writer.append(result);
            } else {
                writer.append("FieldValue.of(");
                if (result instanceof String) {
                    writer.append(javaString((String) result));
                } else {
                    writer.append(result);
                }
                writer.append(")");
            }
        } catch (Exception e) {
            throw new RuntimeException("Failed to create FieldValue from value: " + fieldValue + " error: " + e.getMessage());
        }
        if (!inListOrMap) {
            writer.append(")");
        }
    }

    // uses the most common way to create a new NamedValue, NamedValue.of("key",object)
    private void handleNamedValue(Object fieldValue, StringBuilder writer, int depth, boolean inListOrMap) {
        if (complete) {
            imports.add("import " + fieldValue.getClass().getName() + ";");
        }
        try {
            Field name = fieldValue.getClass().getDeclaredField("name");
            name.setAccessible(true);
            String nameValue = (String) name.get(fieldValue);

            writer.append("NamedValue.of(")
                .append(javaString(nameValue))
                .append(",");

            Field object = fieldValue.getClass().getDeclaredField("value");
            object.setAccessible(true);
            Object objectValue = object.get(fieldValue);

            handleDataTypes(objectValue, nameValue, writer, depth, inListOrMap, true);

        } catch (Exception e) {
            throw new RuntimeException("Failed to create NamedValue from value: " + fieldValue + " error: " + e.getMessage());
        }
        if (!inListOrMap) {
            writer.append(")");
        }
    }

    // similar to namedValue, but key can be an object (usually enum)
    private void handlePair(Object fieldValue, StringBuilder writer, int depth, boolean inListOrMap) {
        if (complete) {
            imports.add("import " + fieldValue.getClass().getName() + ";");
        }
        try {
            Field name = fieldValue.getClass().getDeclaredField("name");
            name.setAccessible(true);
            Object nameValue = name.get(fieldValue);


            writer.append("Pair.of(");

            // not really in a list or map, but no need for the brackets in a Pair either
            handleDataTypes(nameValue, "", writer, depth, true, false);

            writer.append(",");

            Field object = fieldValue.getClass().getDeclaredField("value");
            object.setAccessible(true);
            Object objectValue = object.get(fieldValue);

            handleDataTypes(objectValue, name.getName(), writer, depth, inListOrMap, false);

        } catch (Exception e) {
            throw new RuntimeException("Failed to create Pair from value: " + fieldValue + " error: " + e.getMessage());
        }
        if (!inListOrMap) {
            writer.append(")");
        }
    }

    private void handleDateTime(Object fieldValue, StringBuilder writer, int depth, boolean inListOrMap) {
        if (complete) {
            imports.add("import " + fieldValue.getClass().getName() + ";");
        }
        try {
            Field name = fieldValue.getClass().getDeclaredField("str");
            name.setAccessible(true);
            Object nameValue = name.get(fieldValue);

            if (nameValue != null) {
                writer.append("DateTime.of(");
            } else {
                name = fieldValue.getClass().getDeclaredField("millis");
                name.setAccessible(true);
                nameValue = name.get(fieldValue);
                if (nameValue != null) {
                    writer.append("DateTime.ofEpochMilli(");
                }
            }
            handleDataTypes(nameValue, "", writer, depth, inListOrMap, false);

            // TODO handle DateTime constructor with more than one arg
//            writer.append(",");
//
//            Field object = fieldValue.getClass().getDeclaredField("value");
//            object.setAccessible(true);
//            Object objectValue = object.get(fieldValue);
//
//            handleDataTypes(objectValue, name.getName(), writer, depth, inListOrMap);

        } catch (Exception e) {
            throw new RuntimeException("Failed to create DateTime from str: " + fieldValue + " error: " + e.getMessage());
        }
        if (!inListOrMap) {
            writer.append(")");
        }
    }

    // if a list has only a single element it's always possible to replace it with an instance of the element
    private void handleList(StringBuilder writer, Object list, String name, int depth, boolean inListOrMap,
                            boolean cannotSingleElement) {
        // empty, but required list
        if (((List) list).isEmpty()) {
            if (complete) {
                imports.add("import java.util.List;");
            }
            writer.append("List.of())");
        }
        // if class is an array or a list, find out if just one or multi
        else if (((List) list).size() > 1 || cannotSingleElement || inListOrMap) {
            if (complete) {
                imports.add("import java.util.List;");
            }
            // separate string builder to handle comma separated java 9 List.of
            StringJoiner listJoiner = new StringJoiner(",", "List.of(", ")");
            for (Object element : ((List) list)) {
                StringBuilder listBuilder = new StringBuilder();
                buildFromRequest(element, name, listBuilder, depth);
                listJoiner.add(listBuilder.toString());
            }
            writer.append(listJoiner);
            writer.append(")");
        }
        // need to extrapolate single element
        else {
            buildRecursive(((List) list).get(0), name, writer, depth, inListOrMap, true);
        }
    }

    // if a map has only a single element it's always possible to replace it with its key
    //  and the lambda expression to build the single element
    private void handleMap(StringBuilder writer, Object map, String name, int depth, boolean inListOrMap,
                           boolean cannotSingleElement) {
        // empty, but required map
        if (((Map) map).isEmpty()) {
            if (complete) {
                imports.add("import java.util.Map;");
            }
            writer.append("Map.of())");
        } else if (((Map) map).size() > 1 || cannotSingleElement || inListOrMap) {
            if (complete) {
                imports.add("import java.util.Map;");
            }
            // separate string builder to handle comma separated java 9 Map.of
            StringJoiner listJoiner = new StringJoiner(",", "Map.of(", ")");
            for (Map.Entry<String, Object> entry : ((Map<String, Object>) map).entrySet()) {
                StringBuilder listBuilder = new StringBuilder();
                listBuilder.append(javaString(entry.getKey())).append(", ");
                buildFromRequest(entry.getValue(), name, listBuilder, depth);
                listJoiner.add(listBuilder.toString());
            }
            writer.append(listJoiner);
            if (!inListOrMap) {
                writer.append(")");
            }
        }
        // need to extrapolate single element
        else {
            writer.append(javaString(((Map<?, ?>) map).keySet().iterator().next().toString()))
                .append(", ");
            buildRecursive(((Map<?, ?>) map).entrySet().iterator().next().getValue(), name,
                writer,
                depth, inListOrMap, true);
        }
    }

    // unions are treated like wrappers for the specific inner type
    private void handleUnion(StringBuilder writer, Object union, int depth, boolean inListOrMap) throws NoSuchFieldException,
        IllegalAccessException {

        Field value = union.getClass().getDeclaredField("_value");
        Field kind = union.getClass().getDeclaredField("_kind");
        value.setAccessible(true);
        kind.setAccessible(true);

        writer.append("\n");
        indent(writer, depth);
        writer.append(".");
        String decap = Introspector.decapitalize(kind.get(union).toString());
        writer.append(decap);
        writer.append("(");

        buildRecursive(value.get(union), decap, writer, depth + 1, inListOrMap, false);
        writer.append("\n");
    }

    // A list/map field should be rendered only if the Java client itself would
    // serialize it, even if empty.
    private boolean isDefined(Object o) {
        if (o instanceof Map) {
            return ApiTypeHelper.isDefined((Map<?, ?>) o);
        }
        if (o instanceof List) {
            return ApiTypeHelper.isDefined((List<?>) o);
        }
        // it wasn't a list or map
        return true;
    }
}

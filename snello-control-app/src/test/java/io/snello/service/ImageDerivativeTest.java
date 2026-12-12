package io.snello.service;

import com.sun.net.httpserver.HttpServer;
import io.minio.MinioClient;
import io.snello.api.service.StorageService;
import io.snello.model.events.ImageEvent;
import io.snello.model.pojo.DocumentFormData;
import io.snello.service.rs.DocumentServiceRs;
import io.snello.service.storage.FsStorageService;
import io.snello.service.storage.S3StorageService;
import jakarta.enterprise.event.Event;
import jakarta.ws.rs.core.MultivaluedMap;
import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.core.StreamingOutput;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.lang.reflect.Field;
import java.lang.reflect.Proxy;
import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicReference;

import static io.snello.management.AppConstants.*;
import static org.junit.jupiter.api.Assertions.*;

class ImageDerivativeTest {
    private static final String ID = "fd7729fa-0000-0000-0000-000000000000";

    @TempDir
    Path directory;

    @Test
    void filesystemServesAllGeneratedDerivativesAtThePathsUsedByTheEndpoints() throws Exception {
        FsStorageService storage = new FsStorageService(directory.toString());
        checkDerivatives(storage);
    }

    @Test
    void s3ServesAllGeneratedDerivativesAtThePathsUsedByTheEndpoints() throws Exception {
        Map<String, byte[]> objects = new ConcurrentHashMap<>();
        Map<String, String> contentTypes = new ConcurrentHashMap<>();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            String path = exchange.getRequestURI().getPath();
            String method = exchange.getRequestMethod();
            if ("PUT".equals(method)) {
                objects.put(path, exchange.getRequestBody().readAllBytes());
                contentTypes.put(path, exchange.getRequestHeaders().getFirst("Content-Type"));
            } else if (!path.equals("/test-bucket") && !objects.containsKey(path)) {
                exchange.sendResponseHeaders(404, -1);
                exchange.close();
                return;
            }
            exchange.getResponseHeaders().set("ETag", "\"test-etag\"");
            exchange.getResponseHeaders().set("Last-Modified", "Sat, 12 Dec 2026 12:00:00 GMT");
            if ("HEAD".equals(method) && objects.containsKey(path)) {
                exchange.getResponseHeaders().set("Content-Length", String.valueOf(objects.get(path).length));
                exchange.getResponseHeaders().set("Content-Type", contentTypes.get(path));
            }
            if ("GET".equals(method)) {
                byte[] body = objects.get(path);
                exchange.sendResponseHeaders(200, body.length);
                exchange.getResponseBody().write(body);
            } else {
                exchange.sendResponseHeaders(200, -1);
            }
            exchange.close();
        });
        server.start();
        try {
            MinioClient client = MinioClient.builder()
                    .endpoint("http://127.0.0.1:" + server.getAddress().getPort())
                    .credentials("test-access", "test-secret")
                    .region("us-east-1")
                    .build();
            checkDerivatives(new S3StorageService(client, "test-bucket", null));
            assertEquals("image/webp", contentTypes.get("/test-bucket/photos/" + ID + "_webp.png"));
            assertEquals("image/webp", contentTypes.get("/test-bucket/photos/" + ID + "_webp_10x10.png"));
            assertEquals("image/png", contentTypes.get("/test-bucket/photos/" + ID + "_8x8.png"));
        } finally {
            server.stop(0);
        }
    }

    private void checkDerivatives(StorageService storage) throws Exception {
        Path source = directory.resolve("source.png");
        ImageIO.write(new BufferedImage(40, 20, BufferedImage.TYPE_INT_RGB), "png", source.toFile());
        DocumentFormData upload = new DocumentFormData();
        upload.uuid = ID;
        upload.localFile = source;
        upload.filename = "photo.png";
        upload.mimeType = "image/png";
        upload.table_name = "photos";
        Map<String, Object> metadata = storage.upload(upload);
        String originalPath = (String) metadata.get(DOCUMENT_PATH);
        byte[] original = read(storage, originalPath);
        MemoryApi api = new MemoryApi(metadata);
        ImageService images = new ImageService();
        images.apiService = api;
        images.documentsService = storage;
        AtomicReference<ImageEvent> pending = new AtomicReference<>();
        DocumentServiceRs endpoint = endpoint(storage, api, pending);

        assertDerivative(endpoint, images, pending, "webp", null, original, "image/webp", 40, 20);
        assertDerivative(endpoint, images, pending, "webp", "10x10", original, "image/webp", 10, 5);
        assertDerivative(endpoint, images, pending, "download", "8x8", original, null, 8, 4);
        assertArrayEquals(original, read(storage, originalPath));
        assertEquals(originalPath, api.document.get(DOCUMENT_PATH));
    }

    @Test
    void failedWriteDoesNotMarkDerivativeAsAvailable() throws Exception {
        FsStorageService storage = new FsStorageService(directory.toString()) {
            @Override
            public void writeDerivative(String path, Path source, String mediaType) throws IOException {
                throw new IOException("write failed");
            }
        };
        Path source = directory.resolve("source.png");
        ImageIO.write(new BufferedImage(4, 4, BufferedImage.TYPE_INT_RGB), "png", source.toFile());
        DocumentFormData upload = new DocumentFormData();
        upload.uuid = ID;
        upload.localFile = source;
        upload.filename = "photo.png";
        upload.mimeType = "image/png";
        upload.table_name = "photos";
        MemoryApi api = new MemoryApi(storage.upload(upload));
        ImageService images = new ImageService();
        images.apiService = api;
        images.documentsService = storage;

        images.resize(ID, "2x2");

        assertNull(api.document.get(FORMATS));
    }

    @Test
    void missingUuidInOriginalFilenameCannotOverwriteOriginal() throws Exception {
        FsStorageService storage = new FsStorageService(directory.toString());
        Path original = directory.resolve("photos").resolve(ID).resolve("original.png");
        Files.createDirectories(original.getParent());
        ImageIO.write(new BufferedImage(4, 4, BufferedImage.TYPE_INT_RGB), "png", original.toFile());
        byte[] before = Files.readAllBytes(original);
        Map<String, Object> metadata = new HashMap<>();
        metadata.put(DOCUMENT_PATH, "photos/" + ID + "/original.png");
        metadata.put(DOCUMENT_MIME_TYPE, "image/png");
        MemoryApi api = new MemoryApi(metadata);
        ImageService images = new ImageService();
        images.apiService = api;
        images.documentsService = storage;

        images.resize(ID, "2x2");

        assertArrayEquals(before, Files.readAllBytes(original));
        assertNull(api.document.get(FORMATS));
    }

    private static void assertDerivative(DocumentServiceRs endpoint, ImageService images,
            AtomicReference<ImageEvent> pending, String route, String format, byte[] original,
            String expectedType, int width, int height) throws Exception {
        pending.set(null);
        Response first = request(endpoint, route, format);
        assertArrayEquals(original, bytes(first));
        assertNotNull(pending.get());
        images.onEvent(pending.get());

        Response second = request(endpoint, route, format);
        byte[] derivative = bytes(second);
        if (expectedType != null) {
            assertEquals(expectedType, second.getMediaType().toString());
            assertEquals("RIFF", new String(derivative, 0, 4, java.nio.charset.StandardCharsets.US_ASCII));
            assertEquals("WEBP", new String(derivative, 8, 4, java.nio.charset.StandardCharsets.US_ASCII));
        }
        BufferedImage image = ImageIO.read(new java.io.ByteArrayInputStream(derivative));
        assertNotNull(image);
        assertEquals(width, image.getWidth());
        assertEquals(height, image.getHeight());
    }

    private static Response request(DocumentServiceRs endpoint, String route, String format) throws Exception {
        return "webp".equals(route) ? endpoint.webp(ID, format) : endpoint.download(ID, format);
    }

    private static byte[] bytes(Response response) throws Exception {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        ((StreamingOutput) response.getEntity()).write(bytes);
        return bytes.toByteArray();
    }

    private static byte[] read(StorageService storage, String path) throws Exception {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        storage.streamingOutput(path, "image/png").write(bytes);
        return bytes.toByteArray();
    }

    private static DocumentServiceRs endpoint(StorageService storage, MemoryApi api,
            AtomicReference<ImageEvent> pending) throws Exception {
        DocumentServiceRs endpoint = new DocumentServiceRs();
        set(endpoint, "documentsService", storage);
        set(endpoint, "apiService", api);
        Event<?> event = (Event<?>) Proxy.newProxyInstance(Event.class.getClassLoader(), new Class<?>[] { Event.class },
                (proxy, method, args) -> {
                    if ("fireAsync".equals(method.getName())) {
                        pending.set((ImageEvent) args[0]);
                        return CompletableFuture.completedFuture(args[0]);
                    }
                    throw new UnsupportedOperationException(method.getName());
                });
        set(endpoint, "imageEvent", event);
        return endpoint;
    }

    private static void set(Object target, String name, Object value) throws Exception {
        Field field = target.getClass().getDeclaredField(name);
        field.setAccessible(true);
        field.set(target, value);
    }

    private static class MemoryApi extends ApiService {
        private final Map<String, Object> document;

        MemoryApi(Map<String, Object> document) {
            this.document = new HashMap<>(document);
        }

        @Override
        public Map<String, Object> fetch(MultivaluedMap<String, String> query, String table, String uuid, String key) {
            return new HashMap<>(document);
        }

        @Override
        public Map<String, Object> merge(String table, Map<String, Object> map, String uuid, String key) {
            document.putAll(map);
            return new HashMap<>(document);
        }
    }
}

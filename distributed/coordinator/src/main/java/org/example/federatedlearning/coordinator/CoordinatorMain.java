package org.example.federatedlearning.coordinator;

import io.grpc.Server;
import io.grpc.netty.shaded.io.grpc.netty.NettyServerBuilder;
import java.io.IOException;
import java.net.InetSocketAddress;

public final class CoordinatorMain {
    private static final String DEFAULT_HOST = "127.0.0.1";
    private static final int DEFAULT_PORT = 50051;

    private CoordinatorMain() {}

    public static void main(String[] args) throws IOException, InterruptedException {
        int port;
        try {
            port = args.length == 0 ? DEFAULT_PORT : Integer.parseInt(args[0]);
            if (args.length > 1 || port < 0 || port > 65535) {
                throw new IllegalArgumentException();
            }
        } catch (IllegalArgumentException error) {
            System.err.println("Usage: java -jar coordinator.jar [PORT between 0 and 65535]");
            System.exit(2);
            return;
        }

        String host = System.getenv().getOrDefault("FL_BIND_ADDRESS", DEFAULT_HOST);
        Server server = NettyServerBuilder.forAddress(new InetSocketAddress(host, port))
                .addService(new CoordinatorService())
                .build()
                .start();
        Runtime.getRuntime().addShutdownHook(new Thread(server::shutdownNow));
        System.out.printf("Coordinator listening on %s:%d (PID %d)%n",
                host, server.getPort(), ProcessHandle.current().pid());
        server.awaitTermination();
    }
}

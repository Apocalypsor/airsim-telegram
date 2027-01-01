package moe.dov.telesim.bridge;

record BridgeArguments(String listenHost, int listenPort) {
    static BridgeArguments parse(String[] argv) {
        String host = null;
        int port = 7580;
        for (int index = 0; index < argv.length; index++) {
            switch (argv[index]) {
                case "--listen-host" -> host = requireValue(argv, ++index, "--listen-host");
                case "--listen-port" ->
                        port = parsePort(requireValue(argv, ++index, "--listen-port"));
                default -> throw new IllegalArgumentException("unknown option: " + argv[index]);
            }
        }
        // Anyone who can reach this port hears the call, so never leave the phone.
        if (!"127.0.0.1".equals(host)) {
            throw new IllegalArgumentException("listen host must be 127.0.0.1");
        }
        return new BridgeArguments(host, port);
    }

    private static String requireValue(String[] argv, int index, String option) {
        if (index >= argv.length) {
            throw new IllegalArgumentException("missing value for " + option);
        }
        return argv[index];
    }

    private static int parsePort(String value) {
        final int port;
        try {
            port = Integer.parseInt(value);
        } catch (NumberFormatException error) {
            throw new IllegalArgumentException("invalid listen port", error);
        }
        if (port < 1024 || port > 65535) {
            throw new IllegalArgumentException("listen port out of range");
        }
        return port;
    }
}

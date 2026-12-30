package com.orgzly.android.git;

import org.eclipse.jgit.api.TransportCommand;

public interface GitTransportSetter extends AutoCloseable {
    default void beginSync() {}

    @Override
    default void close() {}

    public TransportCommand setTransport(TransportCommand tc);
}

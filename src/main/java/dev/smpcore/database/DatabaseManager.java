package dev.smpcore.database;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Asynchronous SQLite access.
 *
 * <p>All writes run on one thread, in submission order, each inside its own transaction. SQLite only
 * allows one writer, so this also prevents lock contention. Reads run concurrently (WAL mode) and
 * may not yet see a write that is still queued.</p>
 */
public final class DatabaseManager implements AutoCloseable {

    @FunctionalInterface
    public interface SqlFunction<T> {
        T apply(Connection connection) throws SQLException;
    }

    private final Logger logger;
    private final HikariDataSource dataSource;
    private final ExecutorService writer;
    private final ExecutorService readers;

    public DatabaseManager(Path file, int poolSize, Logger logger) throws SQLException {
        this.logger = logger;
        try {
            Path parent = file.toAbsolutePath().getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
        } catch (IOException exception) {
            throw new SQLException("Could not create the database directory", exception);
        }

        int size = Math.max(2, poolSize);
        HikariConfig config = new HikariConfig();
        config.setPoolName("SMPCore-SQLite");
        config.setDriverClassName("org.sqlite.JDBC");
        config.setJdbcUrl("jdbc:sqlite:" + file.toAbsolutePath());
        config.setMaximumPoolSize(size);
        config.addDataSourceProperty("journal_mode", "WAL");
        config.addDataSourceProperty("synchronous", "NORMAL");
        config.addDataSourceProperty("busy_timeout", "10000");
        config.addDataSourceProperty("foreign_keys", "true");
        config.addDataSourceProperty("transaction_mode", "IMMEDIATE");
        this.dataSource = new HikariDataSource(config);
        this.writer = Executors.newSingleThreadExecutor(threadFactory("SMPCore-DB-Writer"));
        this.readers = Executors.newFixedThreadPool(size - 1, threadFactory("SMPCore-DB-Reader"));
    }

    /** Creates missing tables. Blocking; call once during startup. */
    public void initialize() throws SQLException {
        try (Connection connection = dataSource.getConnection()) {
            connection.setAutoCommit(false);
            Schema.migrate(connection);
            connection.commit();
        }
    }

    /** Runs a read-only operation off the main thread. */
    public <T> CompletableFuture<T> query(SqlFunction<T> function) {
        return submit(readers, () -> {
            try (Connection connection = dataSource.getConnection()) {
                return function.apply(connection);
            }
        });
    }

    /** Runs the function atomically: it commits if it returns and rolls back if it throws. */
    public <T> CompletableFuture<T> transaction(SqlFunction<T> function) {
        return transaction(function, result -> {
        });
    }

    /**
     * Like {@link #transaction(SqlFunction)}, running {@code afterCommit} on the writer thread once the
     * commit succeeded, so caches are updated in commit order.
     */
    public <T> CompletableFuture<T> transaction(SqlFunction<T> function, Consumer<T> afterCommit) {
        return submit(writer, () -> {
            try (Connection connection = dataSource.getConnection()) {
                connection.setAutoCommit(false);
                try {
                    T result = function.apply(connection);
                    connection.commit();
                    afterCommit.accept(result);
                    return result;
                } catch (SQLException | RuntimeException | Error failure) {
                    connection.rollback();
                    throw failure;
                }
            }
        });
    }

    /** Blocks until every write submitted so far has finished. Only for use during shutdown. */
    public void flush() {
        transaction(connection -> null).join();
    }

    /** Runs a single write statement and returns the affected row count. */
    public CompletableFuture<Integer> update(String sql, Object... parameters) {
        return transaction(connection -> execute(connection, sql, parameters));
    }

    /** Executes one statement on an existing connection, for use inside a transaction. */
    public static int execute(Connection connection, String sql, Object... parameters) throws SQLException {
        try (PreparedStatement statement = prepare(connection, sql, parameters)) {
            return statement.executeUpdate();
        }
    }

    /** Prepares a statement and binds the parameters in order. The caller closes it. */
    public static PreparedStatement prepare(Connection connection, String sql, Object... parameters)
            throws SQLException {
        PreparedStatement statement = connection.prepareStatement(sql);
        try {
            for (int i = 0; i < parameters.length; i++) {
                statement.setObject(i + 1, parameters[i]);
            }
        } catch (SQLException exception) {
            statement.close();
            throw exception;
        }
        return statement;
    }

    @FunctionalInterface
    private interface SqlSupplier<T> {
        T get() throws SQLException;
    }

    private <T> CompletableFuture<T> submit(ExecutorService executor, SqlSupplier<T> supplier) {
        CompletableFuture<T> future = new CompletableFuture<>();
        try {
            executor.execute(() -> {
                try {
                    future.complete(supplier.get());
                } catch (Throwable failure) {
                    if (!(failure instanceof TradeException)) {
                        logger.log(Level.SEVERE, "Database operation failed", failure);
                    }
                    future.completeExceptionally(failure);
                }
            });
        } catch (RejectedExecutionException exception) {
            logger.log(Level.SEVERE, "Database operation submitted after shutdown", exception);
            future.completeExceptionally(exception);
        }
        return future;
    }

    private static ThreadFactory threadFactory(String name) {
        AtomicInteger counter = new AtomicInteger();
        return runnable -> {
            Thread thread = new Thread(runnable, name + "-" + counter.incrementAndGet());
            thread.setDaemon(true);
            return thread;
        };
    }

    /** Waits for queued writes to finish, then closes the pool. */
    @Override
    public void close() {
        shutdown(writer);
        shutdown(readers);
        dataSource.close();
    }

    private void shutdown(ExecutorService executor) {
        executor.shutdown();
        try {
            if (!executor.awaitTermination(30, TimeUnit.SECONDS)) {
                logger.severe("Database tasks did not finish in time; some data may be lost.");
                executor.shutdownNow();
            }
        } catch (InterruptedException exception) {
            executor.shutdownNow();
            Thread.currentThread().interrupt();
        }
    }
}

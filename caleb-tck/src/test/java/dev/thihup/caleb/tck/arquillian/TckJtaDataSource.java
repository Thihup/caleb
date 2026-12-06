package dev.thihup.caleb.tck.arquillian;

import dev.thihup.caleb.spi.TransactionProvider;
import jakarta.transaction.Status;
import jakarta.transaction.Transaction;
import jakarta.transaction.TransactionManager;
import jakarta.transaction.TransactionSynchronizationRegistry;
import org.h2.jdbcx.JdbcDataSource;

import javax.sql.DataSource;
import javax.transaction.xa.XAException;
import javax.transaction.xa.XAResource;
import javax.transaction.xa.Xid;
import java.io.PrintWriter;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.UUID;
import java.util.logging.Logger;

/**
 * In-memory H2 {@link DataSource} integrated with {@link TransactionProvider} for TCK JPA/DataSource tests.
 * When invoked inside an active JTA transaction (and {@code transactional=true}), enlist a lightweight
 * {@link XAResource} so JDBC commit/rollback tracks JTA transaction completion accurately.
 */
final class TckJtaDataSource implements DataSource {

    private final String name;
    private final JdbcDataSource delegate;
    private final TransactionProvider transactionProvider;
    private final boolean transactional;
    private final String txResourceKey = "tck.ds.conn." + UUID.randomUUID();

    TckJtaDataSource(String name, String dbName, TransactionProvider transactionProvider, boolean transactional) {
        this.name = name;
        this.transactionProvider = transactionProvider;
        this.transactional = transactional;
        this.delegate = new JdbcDataSource();
        this.delegate.setURL("jdbc:h2:mem:" + sanitizeDbName(dbName) + ";DB_CLOSE_DELAY=-1");
        this.delegate.setUser("sa");
        this.delegate.setPassword("");
    }

    private static String sanitizeDbName(String raw) {
        if (raw == null || raw.isBlank()) {
            return "tckdb";
        }
        return raw.replaceAll("[^a-zA-Z0-9_]", "_");
    }

    @Override
    public Connection getConnection() throws SQLException {
        if (!transactional || transactionProvider == null) {
            return delegate.getConnection();
        }
        TransactionManager tm = transactionProvider.getTransactionManager();
        TransactionSynchronizationRegistry tsr = transactionProvider.getTransactionSynchronizationRegistry();
        if (tm == null || tsr == null) {
            return delegate.getConnection();
        }
        try {
            int status = tm.getStatus();
            if (status != Status.STATUS_ACTIVE && status != Status.STATUS_MARKED_ROLLBACK) {
                return delegate.getConnection();
            }
            Connection existing = (Connection) tsr.getResource(txResourceKey);
            if (existing != null && !existing.isClosed()) {
                return wrapTxConnection(existing);
            }
            Connection realConn = delegate.getConnection();
            realConn.setAutoCommit(false);
            tsr.putResource(txResourceKey, realConn);
            Transaction tx = tm.getTransaction();
            if (tx != null) {
                tx.enlistResource(new JdbcConnectionXAResource(realConn));
            }
            return wrapTxConnection(realConn);
        } catch (SQLException ex) {
            throw ex;
        } catch (Exception ex) {
            throw new SQLException("Failed to enlist H2 connection in JTA transaction for " + name, ex);
        }
    }

    @Override
    public Connection getConnection(String username, String password) throws SQLException {
        return getConnection();
    }

    private static Connection wrapTxConnection(Connection target) {
        return (Connection) Proxy.newProxyInstance(
                Connection.class.getClassLoader(),
                new Class<?>[]{Connection.class},
                (proxy, method, args) -> {
                    String m = method.getName();
                    if ("close".equals(m)) {
                        // Lifecycle managed by JTA XAResource commit/rollback
                        return null;
                    }
                    if ("setAutoCommit".equals(m) || "commit".equals(m) || "rollback".equals(m)) {
                        return null;
                    }
                    try {
                        return method.invoke(target, args);
                    } catch (InvocationTargetException ex) {
                        throw ex.getCause() != null ? ex.getCause() : ex;
                    }
                }
        );
    }

    @Override
    public PrintWriter getLogWriter() throws SQLException {
        return delegate.getLogWriter();
    }

    @Override
    public void setLogWriter(PrintWriter out) throws SQLException {
        delegate.setLogWriter(out);
    }

    @Override
    public void setLoginTimeout(int seconds) throws SQLException {
        delegate.setLoginTimeout(seconds);
    }

    @Override
    public int getLoginTimeout() throws SQLException {
        return delegate.getLoginTimeout();
    }

    @Override
    public Logger getParentLogger() {
        return delegate.getParentLogger();
    }

    @Override
    public <T> T unwrap(Class<T> iface) throws SQLException {
        if (iface.isInstance(this)) {
            return iface.cast(this);
        }
        return delegate.unwrap(iface);
    }

    @Override
    public boolean isWrapperFor(Class<?> iface) throws SQLException {
        return iface.isInstance(this) || delegate.isWrapperFor(iface);
    }

    @Override
    public String toString() {
        return "TckJtaDataSource[" + name + "]";
    }

    private static final class JdbcConnectionXAResource implements XAResource {
        private final Connection connection;
        private int timeout;

        private JdbcConnectionXAResource(Connection connection) {
            this.connection = connection;
        }

        @Override
        public void start(Xid xid, int flags) {
            // Connection already bound with autoCommit=false
        }

        @Override
        public void end(Xid xid, int flags) {
            // No-op
        }

        @Override
        public int prepare(Xid xid) {
            return XA_OK;
        }

        @Override
        public void commit(Xid xid, boolean onePhase) throws XAException {
            try {
                if (!connection.isClosed()) {
                    connection.commit();
                }
            } catch (SQLException ex) {
                XAException xa = new XAException(XAException.XA_RBROLLBACK);
                xa.initCause(ex);
                throw xa;
            } finally {
                closeQuietly();
            }
        }

        @Override
        public void rollback(Xid xid) {
            try {
                if (!connection.isClosed()) {
                    connection.rollback();
                }
            } catch (SQLException ignored) {
                // Best-effort rollback
            } finally {
                closeQuietly();
            }
        }

        @Override
        public void forget(Xid xid) {
            // No-op
        }

        @Override
        public Xid[] recover(int flag) {
            return new Xid[0];
        }

        @Override
        public boolean isSameRM(XAResource xares) {
            return this == xares;
        }

        @Override
        public int getTransactionTimeout() {
            return timeout;
        }

        @Override
        public boolean setTransactionTimeout(int seconds) {
            this.timeout = seconds;
            return true;
        }

        private void closeQuietly() {
            try {
                if (!connection.isClosed()) {
                    connection.close();
                }
            } catch (SQLException ignored) {
                // Best-effort close
            }
        }
    }
}

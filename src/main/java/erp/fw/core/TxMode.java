package erp.fw.core;

/**
 * PostgreSQL transaction mode applied by WorkflowEngine.
 */
public enum TxMode {
    READ_ONLY,
    READ_WRITE,
    SERIALIZABLE_WRITE;

    public boolean isWrite() {
        return this != READ_ONLY;
    }
}

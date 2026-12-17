package erp.fw.core;

import java.sql.SQLException;

/**
 * Contract for every ERP task.
 * <p>
 * Implementations MUST be 100% stateless (only final dependencies, zero mutable instance fields,
 * zero HTTP/template imports) — enforced automatically at build time by ArchUnit.
 *
 * @param <I> immutable input record
 * @param <O> immutable output record
 */
public interface Workflow<I, O> {

    WorkflowSpec spec();

    Class<O> outputType();

    O execute(WorkflowContext ctx, TxContext tx, I input) throws SQLException, DomainException;
}

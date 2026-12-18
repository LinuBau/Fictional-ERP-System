package erp.pilot.music.workflows;

import erp.fw.audit.AuditAction;
import erp.fw.core.DomainError;
import erp.fw.core.DomainException;
import erp.fw.core.Role;
import erp.fw.core.TxContext;
import erp.fw.core.Workflow;
import erp.fw.core.WorkflowContext;
import erp.fw.core.WorkflowSpec;
import erp.pilot.music.model.Track;

import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Set;

/**
 * Employee/Admin workflow: deletes a track and logs an atomic DELETE JSONB snapshot.
 */
public final class DeleteTrackWorkflow implements Workflow<Long, Void> {

    private static final WorkflowSpec SPEC =
            WorkflowSpec.authenticatedWrite("music.track.delete", Set.of(Role.EMPLOYEE, Role.ADMIN));

    @Override
    public WorkflowSpec spec() {
        return SPEC;
    }

    @Override
    public Class<Void> outputType() {
        return Void.class;
    }

    @Override
    public Void execute(WorkflowContext ctx, TxContext tx, Long trackId) throws SQLException {
        if (trackId == null || trackId < 1) {
            throw new DomainException(new DomainError.NotFound("music.tracks", String.valueOf(trackId)));
        }

        Track before;
        try (PreparedStatement ps = tx.conn().prepareStatement(
                "SELECT " + TrackMapper.SELECT_COLUMNS + " FROM music.tracks WHERE id = ? FOR UPDATE")) {
            ps.setLong(1, trackId);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    throw new DomainException(new DomainError.NotFound("music.tracks", String.valueOf(trackId)));
                }
                before = TrackMapper.fromResultSet(rs);
            }
        }

        try (PreparedStatement del = tx.conn().prepareStatement("DELETE FROM music.tracks WHERE id = ?")) {
            del.setLong(1, trackId);
            del.executeUpdate();
        } catch (SQLException e) {
            if ("23503".equals(e.getSQLState())) {
                throw new DomainException(new DomainError.Conflict("error.music.track_in_orders"));
            }
            throw e;
        }

        tx.recordAudit("music.tracks", String.valueOf(trackId), AuditAction.DELETE, before, null);
        return null;
    }
}

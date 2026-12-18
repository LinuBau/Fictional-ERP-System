@import erp.fw.audit.ListAuditLogWorkflow.AuditLogPage
@import erp.fw.audit.ListAuditLogWorkflow.AuditLogRow
@import erp.fw.auth.SessionInfoWorkflow.SessionView
@import erp.fw.web.I18n

@param SessionView session
@param AuditLogPage auditPage

@template.layout(
    pageTitle = I18n.t(session.locale(), "audit.title"),
    locale = session.locale(),
    session = session,
    content = @`
        <section class="card table-wrap">
            <h1>${I18n.t(session.locale(), "audit.title")} (${auditPage.totalCount()})</h1>
            <table class="data-table" id="audit-table">
                <thead>
                <tr>
                    <th>${I18n.t(session.locale(), "audit.col.time")}</th>
                    <th>${I18n.t(session.locale(), "audit.col.workflow")}</th>
                    <th>${I18n.t(session.locale(), "audit.col.actor")}</th>
                    <th>${I18n.t(session.locale(), "audit.col.entity")}</th>
                    <th>${I18n.t(session.locale(), "audit.col.action")}</th>
                    <th>${I18n.t(session.locale(), "audit.col.diff")}</th>
                </tr>
                </thead>
                <tbody>
                @for(AuditLogRow row : auditPage.rows())
                    <tr>
                        <td>${row.executedAt().toString()}</td>
                        <td><code>${row.workflowId()}</code></td>
                        <td>${row.actorUsername() != null ? row.actorUsername() : "-"}</td>
                        <td>${row.entityType()} #${row.entityId()}</td>
                        <td><span class="badge">${row.action()}</span></td>
                        <td>
                            <details>
                                <summary>${I18n.t(session.locale(), "audit.view_json")}</summary>
                                @if(row.beforeStateJson() != null)
                                    <pre class="json-pre">BEFORE: ${row.beforeStateJson()}</pre>
                                @endif
                                @if(row.afterStateJson() != null)
                                    <pre class="json-pre">AFTER: ${row.afterStateJson()}</pre>
                                @endif
                            </details>
                        </td>
                    </tr>
                @endfor
                </tbody>
            </table>
        </section>
    `
)

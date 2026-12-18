@import erp.fw.auth.SessionInfoWorkflow.SessionView
@import erp.fw.web.I18n
@import java.util.Map

@param SessionView session
@param String flashMessage = null
@param String errorMessage = null
@param Map<String, String> employeeFieldErrors = Map.of()

@template.layout(
    pageTitle = I18n.t(session.locale(), "nav.dashboard"),
    locale = session.locale(),
    session = session,
    flashMessage = flashMessage,
    errorMessage = errorMessage,
    content = @`
        <section class="card">
            <h1>${I18n.t(session.locale(), "dashboard.welcome")}, ${session.username()}</h1>
            <p class="muted">${I18n.t(session.locale(), "dashboard.session_info")}</p>
            <p>
                <strong>${I18n.t(session.locale(), "dashboard.role")}:</strong>
                <span class="badge badge-${session.role().name().toLowerCase()}">${I18n.t(session.locale(), "role." + session.role().name())}</span>
            </p>
        </section>

        @if(session.isEmployeeOrAdmin())
            <section class="card" id="employee-admin-panel">
                <h2>${I18n.t(session.locale(), "dashboard.add_employee.title")}</h2>
                <form method="POST" action="/settings/employees" class="stack-form">
                    <input type="hidden" name="_csrf" value="${session.csrfSecret()}">
                    <div class="form-grid">
                        <div class="form-field">
                            <label for="emp-username">${I18n.t(session.locale(), "field.username")}</label>
                            <input id="emp-username" name="username" type="text" minlength="3" maxlength="50" required>
                            @if(employeeFieldErrors.containsKey("username"))
                                <span class="field-error">${I18n.t(session.locale(), employeeFieldErrors.get("username"))}</span>
                            @endif
                        </div>
                        <div class="form-field">
                            <label for="emp-password">${I18n.t(session.locale(), "field.password")}</label>
                            <input id="emp-password" name="password" type="password" minlength="8" required>
                            @if(employeeFieldErrors.containsKey("password"))
                                <span class="field-error">${I18n.t(session.locale(), employeeFieldErrors.get("password"))}</span>
                            @endif
                        </div>
                    </div>
                    <button type="submit" class="btn btn-primary">${I18n.t(session.locale(), "dashboard.add_employee.submit")}</button>
                </form>
            </section>
        @endif

        <section class="card">
            <h2>${I18n.t(session.locale(), "music.catalog.title")}</h2>
            <ul class="module-list">
                <li><a href="/music/catalog">${I18n.t(session.locale(), "music.catalog.title")}</a></li>
                @if(!session.isEmployeeOrAdmin())
                    <li><a href="/music/cart">${I18n.t(session.locale(), "music.cart.title")}</a></li>
                @endif
                @if(session.isEmployeeOrAdmin())
                    <li><a href="/audit">${I18n.t(session.locale(), "audit.title")}</a></li>
                @endif
            </ul>
        </section>
    `
)

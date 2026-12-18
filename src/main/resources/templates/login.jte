@import erp.fw.web.I18n

@param String locale
@param String username = ""
@param String flashMessage = null
@param String errorMessage = null

@template.layout(
    pageTitle = I18n.t(locale, "auth.login.title"),
    locale = locale,
    flashMessage = flashMessage,
    errorMessage = errorMessage,
    content = @`
        <section class="card auth-card">
            <h1>${I18n.t(locale, "auth.login.title")}</h1>
            <p class="muted">${I18n.t(locale, "auth.login.subtitle")}</p>

            <form method="POST" action="/login" class="stack-form">
                <input type="hidden" name="locale" value="${locale}">
                <div class="form-field">
                    <label for="username">${I18n.t(locale, "field.username")}</label>
                    <input id="username" name="username" type="text" value="${username}" required autocomplete="username">
                </div>
                <div class="form-field">
                    <label for="password">${I18n.t(locale, "field.password")}</label>
                    <input id="password" name="password" type="password" required autocomplete="current-password">
                </div>
                <button type="submit" class="btn btn-primary">${I18n.t(locale, "auth.login.submit")}</button>
            </form>

            <p class="auth-footer">
                ${I18n.t(locale, "auth.login.no_account")}
                <a href="/register?lang=${locale}">${I18n.t(locale, "auth.login.register_link")}</a>
            </p>
        </section>
    `
)

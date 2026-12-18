@import erp.fw.web.I18n
@import java.util.Map

@param String locale
@param String username = ""
@param String errorMessage = null
@param Map<String, String> fieldErrors = Map.of()

@template.layout(
    pageTitle = I18n.t(locale, "auth.register.title"),
    locale = locale,
    errorMessage = errorMessage,
    content = @`
        <section class="card auth-card">
            <h1>${I18n.t(locale, "auth.register.title")}</h1>
            <p class="muted">${I18n.t(locale, "auth.register.subtitle")}</p>

            <form method="POST" action="/register" class="stack-form">
                <div class="form-field">
                    <label for="username">${I18n.t(locale, "field.username")}</label>
                    <input id="username" name="username" type="text" value="${username}" minlength="3" maxlength="50" required autocomplete="username">
                    @if(fieldErrors.containsKey("username"))
                        <span class="field-error">${I18n.t(locale, fieldErrors.get("username"))}</span>
                    @endif
                </div>
                <div class="form-field">
                    <label for="password">${I18n.t(locale, "field.password")}</label>
                    <input id="password" name="password" type="password" minlength="8" required autocomplete="new-password">
                    @if(fieldErrors.containsKey("password"))
                        <span class="field-error">${I18n.t(locale, fieldErrors.get("password"))}</span>
                    @endif
                </div>
                <div class="form-field">
                    <label for="confirmPassword">${I18n.t(locale, "field.confirm_password")}</label>
                    <input id="confirmPassword" name="confirmPassword" type="password" minlength="8" required autocomplete="new-password">
                    @if(fieldErrors.containsKey("confirmPassword"))
                        <span class="field-error">${I18n.t(locale, fieldErrors.get("confirmPassword"))}</span>
                    @endif
                </div>
                <div class="form-field">
                    <label for="locale">${I18n.t(locale, "field.language")}</label>
                    <select id="locale" name="locale">
                        <option value="de" selected="${"de".equals(locale)}">Deutsch</option>
                        <option value="en" selected="${"en".equals(locale)}">English</option>
                        <option value="fr" selected="${"fr".equals(locale)}">Français</option>
                        <option value="sv" selected="${"sv".equals(locale)}">Svenska</option>
                    </select>
                </div>
                <button type="submit" class="btn btn-primary">${I18n.t(locale, "auth.register.submit")}</button>
            </form>

            <p class="auth-footer">
                ${I18n.t(locale, "auth.register.have_account")}
                <a href="/login?lang=${locale}">${I18n.t(locale, "auth.register.login_link")}</a>
            </p>
        </section>
    `
)

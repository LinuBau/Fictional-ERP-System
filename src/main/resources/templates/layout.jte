@import erp.fw.auth.SessionInfoWorkflow.SessionView
@import erp.fw.web.I18n
@import gg.jte.Content

@param String pageTitle
@param String locale
@param SessionView session = null
@param String flashMessage = null
@param String errorMessage = null
@param Content content

<!DOCTYPE html>
<html lang="${locale}">
<head>
    <meta charset="UTF-8">
    <meta name="viewport" content="width=device-width, initial-scale=1.0">
    <title>${pageTitle} — ${I18n.t(locale, "app.title")}</title>
    <link rel="stylesheet" href="/css/app.css">
</head>
<body>
<header class="topbar">
    <div class="container topbar-inner">
        <a class="brand" href="${session != null ? "/dashboard" : "/login"}">${I18n.t(locale, "app.title")}</a>
        @if(session != null)
            <nav class="nav-links" aria-label="Main navigation">
                <a href="/dashboard">${I18n.t(locale, "nav.dashboard")}</a>
                <a href="/music/catalog">${I18n.t(locale, "music.catalog.title")}</a>
                @if(!session.isEmployeeOrAdmin())
                    <a href="/music/cart">${I18n.t(locale, "music.cart.title")}</a>
                @endif
                @if(session.isEmployeeOrAdmin())
                    <a href="/audit">${I18n.t(locale, "audit.title")}</a>
                @endif
                <span class="nav-user">
                    <strong>${session.username()}</strong>
                    <span class="badge badge-${session.role().name().toLowerCase()}">${I18n.t(locale, "role." + session.role().name())}</span>
                </span>
                <form method="POST" action="/settings/locale" class="inline-form">
                    <input type="hidden" name="_csrf" value="${session.csrfSecret()}">
                    <label class="sr-only" for="nav-locale">${I18n.t(locale, "nav.language")}</label>
                    <select id="nav-locale" name="locale">
                        <option value="de" selected="${"de".equals(locale)}">Deutsch</option>
                        <option value="en" selected="${"en".equals(locale)}">English</option>
                        <option value="fr" selected="${"fr".equals(locale)}">Français</option>
                        <option value="sv" selected="${"sv".equals(locale)}">Svenska</option>
                    </select>
                    <button type="submit" class="btn btn-secondary btn-sm">${I18n.t(locale, "nav.save_language")}</button>
                </form>
                <form method="POST" action="/logout" class="inline-form">
                    <input type="hidden" name="_csrf" value="${session.csrfSecret()}">
                    <button type="submit" class="btn btn-ghost btn-sm">${I18n.t(locale, "nav.logout")}</button>
                </form>
            </nav>
        @else
            <nav class="lang-links" aria-label="Language">
                <a href="?lang=de" class="${"de".equals(locale) ? "active" : ""}">DE</a>
                <a href="?lang=en" class="${"en".equals(locale) ? "active" : ""}">EN</a>
                <a href="?lang=fr" class="${"fr".equals(locale) ? "active" : ""}">FR</a>
                <a href="?lang=sv" class="${"sv".equals(locale) ? "active" : ""}">SV</a>
            </nav>
        @endif
    </div>
</header>

<main class="container main-content">
    @if(flashMessage != null && !flashMessage.isBlank())
        <div class="alert alert-success" role="status">${flashMessage}</div>
    @endif
    @if(errorMessage != null && !errorMessage.isBlank())
        <div class="alert alert-error" role="alert">${errorMessage}</div>
    @endif
    ${content}
</main>
</body>
</html>

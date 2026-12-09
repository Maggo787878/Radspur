package main

import (
	"path/filepath"
	"testing"
)

func TestUISettingsPerUser(t *testing.T) {
	_, ts := startServer(t, testConfig(filepath.Join(t.TempDir(), "s.db")))
	admin := newBrowser(t, ts)
	admin.login("admin", adminPW)
	anna := inviteUser(t, ts, admin, "anna", "anna-pass-123")

	var got uiSettings
	expect(t, "Standard", admin.json("GET", "/api/web/me/settings", nil, &got), 200)
	if got != (uiSettings{Theme: "system", Style: "standard"}) {
		t.Errorf("Standard: %+v", got)
	}
	expect(t, "speichern", admin.json("PUT", "/api/web/me/settings", uiSettings{Theme: "dark", Style: "ios", Accent: "#e8590c"}, &got), 200)
	admin.json("GET", "/api/web/me/settings", nil, &got)
	if got != (uiSettings{Theme: "dark", Style: "ios", Accent: "#e8590c"}) {
		t.Errorf("gespeichert: %+v", got)
	}
	// anderer Benutzer unberührt
	anna.json("GET", "/api/web/me/settings", nil, &got)
	if got.Theme != "system" || got.Accent != "" {
		t.Errorf("Anna: %+v", got)
	}
	// ungültige Werte
	c, _ := admin.do("PUT", "/api/web/me/settings", map[string]string{"accent": "red; background:url(x)"})
	expect(t, "Farbe mit CSS", c, 400)
	admin.json("PUT", "/api/web/me/settings", map[string]string{"theme": "neon", "style": "x"}, &got)
	if got.Theme != "system" || got.Style != "standard" {
		t.Errorf("unbekannte Werte: %+v", got)
	}
	// ohne Anmeldung
	c, _ = newBrowser(t, ts).do("GET", "/api/web/me/settings", nil)
	if c == 200 {
		t.Error("ohne Anmeldung erreichbar")
	}
}

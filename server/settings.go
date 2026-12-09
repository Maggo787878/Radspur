package main

import (
	"encoding/json"
	"net/http"
	"regexp"
)

// Darstellung der Weboberfläche, pro Benutzer gespeichert (gilt auf jedem Gerät).
type uiSettings struct {
	Theme  string `json:"theme"`  // system | light | dark
	Style  string `json:"style"`  // standard | ios
	Accent string `json:"accent"` // #rrggbb, leer = Standardfarbe des Stils
}

var hexColor = regexp.MustCompile(`^#[0-9a-f]{6}$`)

func (u *uiSettings) normalize() {
	if u.Theme != "light" && u.Theme != "dark" {
		u.Theme = "system"
	}
	if u.Style != "ios" {
		u.Style = "standard"
	}
	if !hexColor.MatchString(u.Accent) {
		u.Accent = ""
	}
}

func (s *server) getSettings(w http.ResponseWriter, r *http.Request) {
	var raw string
	var u uiSettings
	if err := s.db.QueryRow(`SELECT settings FROM users WHERE id=?`, currentUser(r).ID).Scan(&raw); err != nil {
		httpErr(w, err, 500)
		return
	}
	_ = json.Unmarshal([]byte(raw), &u)
	u.normalize()
	writeJSON(w, u)
}

func (s *server) putSettings(w http.ResponseWriter, r *http.Request) {
	var u uiSettings
	if err := json.NewDecoder(http.MaxBytesReader(w, r.Body, 4096)).Decode(&u); err != nil {
		httpErr(w, err, http.StatusBadRequest)
		return
	}
	if u.Accent != "" && !hexColor.MatchString(u.Accent) {
		http.Error(w, "Farbe als #rrggbb angeben", http.StatusBadRequest)
		return
	}
	u.normalize()
	b, _ := json.Marshal(u)
	if _, err := s.db.Exec(`UPDATE users SET settings=? WHERE id=?`, string(b), currentUser(r).ID); err != nil {
		httpErr(w, err, 500)
		return
	}
	writeJSON(w, u)
}

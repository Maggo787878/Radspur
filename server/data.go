package main

import (
	"database/sql"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"net/http"
	"strings"
	"time"
)

// Alle Abfragen hier sind auf den angemeldeten Benutzer (currentUser) beschränkt.

// ---------- Alte „Handy finden“-Schnittstelle ----------

// postLocations nimmt Positionsmeldungen älterer App-Versionen (bis 0.5.x)
// entgegen, verwirft sie und meldet „keine Befehle“, damit diese Apps nicht
// ständig Fehler anzeigen. Die Funktion „Handy finden“ gibt es nicht mehr.
func (s *server) postLocations(w http.ResponseWriter, r *http.Request) {
	_, _ = io.Copy(io.Discard, io.LimitReader(r.Body, 1<<20))
	writeJSON(w, map[string]any{"commands": []any{}})
}

// ---------- Touren ----------

type tourPoint struct {
	TS    int64    `json:"ts"`
	Lat   float64  `json:"lat"`
	Lon   float64  `json:"lon"`
	Alt   *float64 `json:"alt,omitempty"`
	Speed *float64 `json:"speed,omitempty"`
	Acc   *float64 `json:"acc,omitempty"` // Genauigkeit in m (von der App)
}

type tour struct {
	ID        int64   `json:"id"`
	ClientID  string  `json:"clientId"`
	Name      string  `json:"name"`
	StartTS   int64   `json:"startTs"`
	EndTS     int64   `json:"endTs"`
	DistanceM float64 `json:"distanceM"`
	MovingS   int64   `json:"movingS"`
	MaxSpeed  float64 `json:"maxSpeed"`
	ElevGain  float64 `json:"elevGain"`
	Type      string  `json:"type"`
	Source    string  `json:"source,omitempty"` // app | gpx | manual
	Edited    bool    `json:"edited,omitempty"` // im Web nachbearbeitet
	userID    int64
	Points    []tourPoint `json:"points,omitempty"`
}

// Sportarten, wie sie die App sendet.
var sports = map[string]bool{"bike": true, "run": true, "zwift": true}

// Herkunft einer Tour: App-Aufzeichnung, GPX-Import, von Hand eingetragen.
var sources = map[string]bool{"app": true, "gpx": true, "manual": true}

// gpxBaseID: GPX-Importe im Web hängen die Benutzer-ID an die client_id an
// („gpx-<hash>-<uid>“); die App sendet „gpx-<hash>“. Beide meinen dieselbe Datei.
func gpxBaseID(cid string, uid int64) string {
	return strings.TrimSuffix(cid, fmt.Sprintf("-%d", uid))
}

func (s *server) postTour(w http.ResponseWriter, r *http.Request) {
	uid := currentUser(r).ID
	var t tour
	if err := json.NewDecoder(r.Body).Decode(&t); err != nil {
		httpErr(w, err, http.StatusBadRequest)
		return
	}
	if !sources[t.Source] {
		t.Source = "app" // ältere App-Versionen senden keine Herkunft
	}
	if !sports[t.Type] {
		t.Type = "bike" // ältere App-Versionen senden keinen Typ
	}
	if t.ClientID == "" || (len(t.Points) == 0 && t.Source != "manual") {
		httpErr(w, errors.New("clientId und points erforderlich"), http.StatusBadRequest)
		return
	}
	if t.Source == "manual" {
		if msg := validValues(t.DistanceM, t.MovingS, t.ElevGain); msg != "" {
			http.Error(w, msg, http.StatusBadRequest)
			return
		}
	}
	if t.Source == "gpx" {
		// Dieselbe Datei wurde schon im Web importiert → nichts doppelt anlegen.
		var n int
		_ = s.db.QueryRow(`SELECT COUNT(*) FROM tours WHERE user_id=? AND client_id=?`, uid, fmt.Sprintf("%s-%d", t.ClientID, uid)).Scan(&n)
		if n > 0 {
			w.WriteHeader(http.StatusNoContent)
			return
		}
	}
	if t.Name == "" {
		t.Name = time.UnixMilli(t.StartTS).Format("02.01.2006 15:04")
	}
	var edited bool
	if s.db.QueryRow(`SELECT edited FROM tours WHERE client_id=? AND user_id=?`, t.ClientID, uid).Scan(&edited) == nil && edited {
		w.WriteHeader(http.StatusNoContent) // im Web bearbeitet – Handy-Stand nicht übernehmen
		return
	}
	pts, _ := json.Marshal(t.Points)
	if t.Points == nil {
		pts = []byte("[]")
	}
	// Upsert nur auf eigene Touren: gehört die client_id einem anderen
	// Benutzer, greift das WHERE nicht und es wird nichts geändert.
	res, err := s.db.Exec(`INSERT INTO tours(user_id,client_id,name,start_ts,end_ts,distance_m,moving_s,max_speed,elev_gain,points,type,source)
		VALUES(?,?,?,?,?,?,?,?,?,?,?,?)
		ON CONFLICT(client_id) DO UPDATE SET name=excluded.name,start_ts=excluded.start_ts,end_ts=excluded.end_ts,
		distance_m=excluded.distance_m,moving_s=excluded.moving_s,max_speed=excluded.max_speed,elev_gain=excluded.elev_gain,
		points=excluded.points,type=excluded.type,source=excluded.source
		WHERE tours.user_id=excluded.user_id`,
		uid, t.ClientID, t.Name, t.StartTS, t.EndTS, t.DistanceM, t.MovingS, t.MaxSpeed, t.ElevGain, string(pts), t.Type, t.Source)
	if err != nil {
		httpErr(w, err, 500)
		return
	}
	if n, _ := res.RowsAffected(); n == 0 {
		http.Error(w, "clientId gehört einem anderen Benutzer", http.StatusConflict)
		return
	}
	w.WriteHeader(http.StatusNoContent)
}

func (s *server) listTours(w http.ResponseWriter, r *http.Request) {
	rows, err := s.db.Query(`SELECT id,client_id,name,start_ts,end_ts,distance_m,moving_s,max_speed,elev_gain,type,source,edited
		FROM tours WHERE user_id=? ORDER BY start_ts DESC`, currentUser(r).ID)
	if err != nil {
		httpErr(w, err, 500)
		return
	}
	defer rows.Close()
	out := []tour{}
	for rows.Next() {
		var t tour
		if err := rows.Scan(&t.ID, &t.ClientID, &t.Name, &t.StartTS, &t.EndTS, &t.DistanceM, &t.MovingS, &t.MaxSpeed, &t.ElevGain, &t.Type, &t.Source, &t.Edited); err != nil {
			httpErr(w, err, 500)
			return
		}
		out = append(out, t)
	}
	writeJSON(w, out)
}

func (s *server) loadTour(r *http.Request) (*tour, error) {
	var t tour
	var pts string
	err := s.db.QueryRow(`SELECT id,client_id,name,start_ts,end_ts,distance_m,moving_s,max_speed,elev_gain,type,source,edited,points
		FROM tours WHERE id=? AND user_id=?`, r.PathValue("id"), currentUser(r).ID).
		Scan(&t.ID, &t.ClientID, &t.Name, &t.StartTS, &t.EndTS, &t.DistanceM, &t.MovingS, &t.MaxSpeed, &t.ElevGain, &t.Type, &t.Source, &t.Edited, &pts)
	if err != nil {
		return nil, err
	}
	if err := json.Unmarshal([]byte(pts), &t.Points); err != nil {
		return nil, err
	}
	return &t, nil
}

func (s *server) getTour(w http.ResponseWriter, r *http.Request) {
	t, err := s.loadTour(r)
	if errors.Is(err, sql.ErrNoRows) {
		http.NotFound(w, r)
		return
	} else if err != nil {
		httpErr(w, err, 500)
		return
	}
	writeJSON(w, t)
}

func (s *server) deleteTour(w http.ResponseWriter, r *http.Request) {
	res, err := s.db.Exec(`DELETE FROM tours WHERE id=? AND user_id=?`, r.PathValue("id"), currentUser(r).ID)
	if err != nil {
		httpErr(w, err, 500)
		return
	}
	if n, _ := res.RowsAffected(); n == 0 {
		http.NotFound(w, r)
		return
	}
	w.WriteHeader(http.StatusNoContent)
}

func xmlEscape(s string) string {
	r := strings.NewReplacer("&", "&amp;", "<", "&lt;", ">", "&gt;", `"`, "&quot;", "'", "&apos;")
	return r.Replace(s)
}

func (s *server) tourGPX(w http.ResponseWriter, r *http.Request) {
	t, err := s.loadTour(r)
	if errors.Is(err, sql.ErrNoRows) {
		http.NotFound(w, r)
		return
	} else if err != nil {
		httpErr(w, err, 500)
		return
	}
	w.Header().Set("Content-Type", "application/gpx+xml")
	w.Header().Set("Content-Disposition", fmt.Sprintf(`attachment; filename="radspur-%d.gpx"`, t.ID))
	var b strings.Builder
	b.WriteString(`<?xml version="1.0" encoding="UTF-8"?>` + "\n")
	b.WriteString(`<gpx version="1.1" creator="Radspur" xmlns="http://www.topografix.com/GPX/1/1">` + "\n")
	gpxType := "cycling"
	if t.Type == "run" {
		gpxType = "running"
	}
	fmt.Fprintf(&b, "<trk><name>%s</name><type>%s</type><trkseg>\n", xmlEscape(t.Name), gpxType)
	for _, p := range t.Points {
		fmt.Fprintf(&b, `<trkpt lat="%.7f" lon="%.7f">`, p.Lat, p.Lon)
		if p.Alt != nil {
			fmt.Fprintf(&b, "<ele>%.1f</ele>", *p.Alt)
		}
		fmt.Fprintf(&b, "<time>%s</time></trkpt>\n", time.UnixMilli(p.TS).UTC().Format(time.RFC3339))
	}
	b.WriteString("</trkseg></trk></gpx>\n")
	w.Write([]byte(b.String()))
}

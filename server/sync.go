package main

import (
	"database/sql"
	"encoding/json"
	"errors"
	"fmt"
	"net/http"
	"strconv"
	"strings"
)

// ---------- Abgleich Server ↔ App ----------
//
// tours.updated (ms) wird per Trigger bei jedem Anlegen/Ändern gesetzt, Löschungen
// landen per Trigger in deleted_tours. Die App fragt „was hat sich seit X geändert?“
// und holt Streckenpunkte nur bei Bedarf.

const syncSchema = `
CREATE TABLE IF NOT EXISTS deleted_tours (
  user_id INTEGER NOT NULL,
  client_id TEXT NOT NULL,
  deleted_at INTEGER NOT NULL
);
CREATE INDEX IF NOT EXISTS idx_deleted_tours ON deleted_tours(user_id, deleted_at);
CREATE INDEX IF NOT EXISTS idx_tours_sync ON tours(user_id, updated, id);
CREATE TRIGGER IF NOT EXISTS tours_touch_insert AFTER INSERT ON tours BEGIN
  UPDATE tours SET updated = CAST((julianday('now') - 2440587.5) * 86400000 AS INTEGER) WHERE id = NEW.id;
END;
CREATE TRIGGER IF NOT EXISTS tours_touch_update AFTER UPDATE ON tours WHEN NEW.updated = OLD.updated BEGIN
  UPDATE tours SET updated = CAST((julianday('now') - 2440587.5) * 86400000 AS INTEGER) WHERE id = NEW.id;
END;
CREATE TRIGGER IF NOT EXISTS tours_tombstone AFTER DELETE ON tours WHEN OLD.user_id IS NOT NULL BEGIN
  INSERT INTO deleted_tours(user_id, client_id, deleted_at)
  VALUES (OLD.user_id, OLD.client_id, CAST((julianday('now') - 2440587.5) * 86400000 AS INTEGER));
END;
`

// migrateSync: Spalte updated anlegen (bestehende Touren = jetzt), dann Tabelle und Trigger.
func migrateSync(db *sql.DB) error {
	ok, err := hasColumn(db, "tours", "updated")
	if err != nil {
		return err
	}
	if !ok {
		if _, err := db.Exec(`ALTER TABLE tours ADD COLUMN updated INTEGER NOT NULL DEFAULT 0`); err != nil {
			return err
		}
	}
	if _, err := db.Exec(`UPDATE tours SET updated=? WHERE updated=0`, nowMs()); err != nil {
		return err
	}
	_, err = db.Exec(syncSchema)
	return err
}

const syncPageSize = 50

type syncTour struct {
	ClientID   string  `json:"clientId"`
	Name       string  `json:"name"`
	Type       string  `json:"type"`
	Source     string  `json:"source"`
	StartTS    int64   `json:"startTs"`
	EndTS      int64   `json:"endTs"`
	DistanceM  float64 `json:"distanceM"`
	MovingS    int64   `json:"movingS"`
	MaxSpeed   float64 `json:"maxSpeed"`
	ElevGain   float64 `json:"elevGain"`
	Edited     bool    `json:"edited"`
	Updated    int64   `json:"updated"`
	PointCount int     `json:"pointCount"`
}

// deviceSync: GET /api/device/sync?since=<ms>&cursor=<updated>:<id>
// Liefert geänderte Touren (ohne Punkte) seitenweise; gelöschte nur auf der ersten Seite.
func (s *server) deviceSync(w http.ResponseWriter, r *http.Request) {
	uid := currentUser(r).ID
	since, _ := strconv.ParseInt(r.URL.Query().Get("since"), 10, 64)
	cu, ci := since, int64(0)
	cursor := r.URL.Query().Get("cursor")
	if cursor != "" {
		a, b, ok := strings.Cut(cursor, ":")
		x, e1 := strconv.ParseInt(a, 10, 64)
		y, e2 := strconv.ParseInt(b, 10, 64)
		if !ok || e1 != nil || e2 != nil {
			http.Error(w, "ungültiger cursor", http.StatusBadRequest)
			return
		}
		cu, ci = x, y
	}
	now := nowMs()
	rows, err := s.db.Query(`SELECT id,client_id,name,type,source,start_ts,end_ts,distance_m,moving_s,max_speed,elev_gain,edited,updated,
		json_array_length(points) FROM tours
		WHERE user_id=? AND updated > ? AND (updated > ? OR (updated = ? AND id > ?))
		ORDER BY updated, id LIMIT ?`, uid, since, cu, cu, ci, syncPageSize)
	if err != nil {
		httpErr(w, err, 500)
		return
	}
	defer rows.Close()
	out := struct {
		Now     int64      `json:"now"`
		Tours   []syncTour `json:"tours"`
		Next    string     `json:"next"`
		Deleted []string   `json:"deleted"`
	}{Now: now, Tours: []syncTour{}, Deleted: []string{}}
	var lastID int64
	for rows.Next() {
		var t syncTour
		if err := rows.Scan(&lastID, &t.ClientID, &t.Name, &t.Type, &t.Source, &t.StartTS, &t.EndTS, &t.DistanceM, &t.MovingS,
			&t.MaxSpeed, &t.ElevGain, &t.Edited, &t.Updated, &t.PointCount); err != nil {
			httpErr(w, err, 500)
			return
		}
		out.Tours = append(out.Tours, t)
	}
	if len(out.Tours) == syncPageSize {
		out.Next = fmt.Sprintf("%d:%d", out.Tours[len(out.Tours)-1].Updated, lastID)
	}
	if cursor == "" {
		drows, err := s.db.Query(`SELECT client_id FROM deleted_tours WHERE user_id=? AND deleted_at > ?
			AND client_id NOT IN (SELECT client_id FROM tours WHERE user_id=?)`, uid, since, uid)
		if err != nil {
			httpErr(w, err, 500)
			return
		}
		defer drows.Close()
		for drows.Next() {
			var c string
			if drows.Scan(&c) == nil {
				out.Deleted = append(out.Deleted, c)
			}
		}
	}
	writeJSON(w, out)
}

// devicePoints: GET /api/device/tours/{clientId}/points
func (s *server) devicePoints(w http.ResponseWriter, r *http.Request) {
	var pts string
	err := s.db.QueryRow(`SELECT points FROM tours WHERE client_id=? AND user_id=?`, r.PathValue("clientId"), currentUser(r).ID).Scan(&pts)
	if errors.Is(err, sql.ErrNoRows) {
		http.NotFound(w, r)
		return
	} else if err != nil {
		httpErr(w, err, 500)
		return
	}
	var p []tourPoint
	_ = json.Unmarshal([]byte(pts), &p)
	if p == nil {
		p = []tourPoint{}
	}
	writeJSON(w, p)
}

// deviceDeleteTour: DELETE /api/device/tours/{clientId} – idempotent (204 auch wenn schon weg).
// Auch der vom Web importierte Zwilling „<id>-<uid>“ derselben GPX-Datei wird entfernt.
func (s *server) deviceDeleteTour(w http.ResponseWriter, r *http.Request) {
	uid := currentUser(r).ID
	cid := r.PathValue("clientId")
	if _, err := s.db.Exec(`DELETE FROM tours WHERE user_id=? AND client_id IN (?,?)`, uid, cid, fmt.Sprintf("%s-%d", cid, uid)); err != nil {
		httpErr(w, err, 500)
		return
	}
	w.WriteHeader(http.StatusNoContent)
}

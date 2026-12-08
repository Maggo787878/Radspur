package main

import (
	"database/sql"
	"encoding/json"
	"errors"
	"net/http"
	"time"
)

// ---------- Touren nachbearbeiten (Web) ----------
// Bearbeitete Touren werden markiert (edited = 1); erneute Uploads vom Handy
// überschreiben sie dann nicht mehr (siehe postTour).

func (s *server) saveEditedTour(t *tour) error {
	pts, _ := json.Marshal(t.Points)
	if t.Points == nil {
		pts = []byte("[]")
	}
	_, err := s.db.Exec(`UPDATE tours SET start_ts=?,end_ts=?,distance_m=?,moving_s=?,max_speed=?,elev_gain=?,points=?,edited=1
		WHERE id=? AND user_id=?`, t.StartTS, t.EndTS, t.DistanceM, t.MovingS, t.MaxSpeed, t.ElevGain, string(pts), t.ID, t.userID)
	return err
}

// loadOwnTour lädt eine eigene Tour samt Punkten oder schreibt 404.
func (s *server) loadOwnTour(w http.ResponseWriter, r *http.Request) *tour {
	t, err := s.loadTour(r)
	if errors.Is(err, sql.ErrNoRows) {
		http.NotFound(w, r)
		return nil
	} else if err != nil {
		httpErr(w, err, 500)
		return nil
	}
	t.userID = currentUser(r).ID
	return t
}

// trimTour: Anfang und Ende abschneiden (Punktindizes from..to einschließlich), dann neu berechnen.
func (s *server) trimTour(w http.ResponseWriter, r *http.Request) {
	var in struct{ From, To int }
	if err := json.NewDecoder(r.Body).Decode(&in); err != nil {
		httpErr(w, err, http.StatusBadRequest)
		return
	}
	t := s.loadOwnTour(w, r)
	if t == nil {
		return
	}
	if len(t.Points) < 2 {
		http.Error(w, "Tour hat keinen Streckenverlauf", http.StatusUnprocessableEntity)
		return
	}
	if in.From < 0 || in.To >= len(t.Points) || in.To-in.From < 1 {
		http.Error(w, "Ungültiger Bereich", http.StatusBadRequest)
		return
	}
	t.Points = append([]tourPoint(nil), t.Points[in.From:in.To+1]...)
	t.StartTS, t.EndTS = t.Points[0].TS, t.Points[len(t.Points)-1].TS
	applyStats(t)
	if err := s.saveEditedTour(t); err != nil {
		httpErr(w, err, 500)
		return
	}
	writeJSON(w, map[string]any{"distanceM": t.DistanceM, "points": len(t.Points)})
}

// recalcTour: Werte mit der aktuellen GPS-Filterung neu berechnen. Bei Handy-Touren
// werden die verworfenen Zickzack-Punkte entfernt; GPX-Tracks bleiben vollständig.
func (s *server) recalcTour(w http.ResponseWriter, r *http.Request) {
	t := s.loadOwnTour(w, r)
	if t == nil {
		return
	}
	if len(t.Points) < 2 {
		http.Error(w, "Tour hat keinen Streckenverlauf", http.StatusUnprocessableEntity)
		return
	}
	before := t.DistanceM
	kept := applyStats(t)
	if t.Source != "gpx" && len(kept) >= 2 {
		pts := make([]tourPoint, 0, len(kept))
		for _, i := range kept {
			pts = append(pts, t.Points[i])
		}
		t.Points = pts
	}
	if err := s.saveEditedTour(t); err != nil {
		httpErr(w, err, 500)
		return
	}
	writeJSON(w, map[string]any{"before": before, "distanceM": t.DistanceM, "maxSpeed": t.MaxSpeed, "points": len(t.Points)})
}

// setTourValues: Distanz, Zeit, Höhenmeter (und optional Höchstgeschwindigkeit) von Hand setzen.
func (s *server) setTourValues(w http.ResponseWriter, r *http.Request) {
	var in struct {
		DistanceM float64  `json:"distanceM"`
		MovingS   int64    `json:"movingS"`
		ElevGain  float64  `json:"elevGain"`
		MaxSpeed  *float64 `json:"maxSpeed"`
	}
	if err := json.NewDecoder(r.Body).Decode(&in); err != nil {
		httpErr(w, err, http.StatusBadRequest)
		return
	}
	if msg := validValues(in.DistanceM, in.MovingS, in.ElevGain); msg != "" {
		http.Error(w, msg, http.StatusBadRequest)
		return
	}
	if in.MaxSpeed != nil && (*in.MaxSpeed < 0 || *in.MaxSpeed > 30) {
		http.Error(w, "Höchstgeschwindigkeit muss zwischen 0 und 108 km/h liegen", http.StatusBadRequest)
		return
	}
	t := s.loadOwnTour(w, r)
	if t == nil {
		return
	}
	t.DistanceM, t.MovingS, t.ElevGain = in.DistanceM, in.MovingS, in.ElevGain
	if in.MaxSpeed != nil {
		t.MaxSpeed = *in.MaxSpeed
	}
	if len(t.Points) == 0 { // manuelle Tour: Ende aus Start + Zeit
		t.EndTS = t.StartTS + in.MovingS*int64(time.Second/time.Millisecond)
	}
	if err := s.saveEditedTour(t); err != nil {
		httpErr(w, err, 500)
		return
	}
	w.WriteHeader(http.StatusNoContent)
}

func validValues(distanceM float64, movingS int64, elev float64) string {
	switch {
	case distanceM < 100 || distanceM > 1_000_000:
		return "Distanz muss zwischen 0,1 und 1000 km liegen"
	case movingS < 60 || movingS > 48*3600:
		return "Zeit muss zwischen 1 Minute und 48 Stunden liegen"
	case distanceM/float64(movingS) > 30:
		return "Distanz und Zeit ergeben über 108 km/h – bitte prüfen"
	case elev < 0 || elev > 20000:
		return "Höhenmeter müssen zwischen 0 und 20 000 liegen"
	}
	return ""
}

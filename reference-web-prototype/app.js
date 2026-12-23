const $ = (selector, parent = document) => parent.querySelector(selector);
const $$ = (selector, parent = document) => [...parent.querySelectorAll(selector)];
const dayKey = (date) => `${date.getFullYear()}-${String(date.getMonth() + 1).padStart(2, "0")}-${String(date.getDate()).padStart(2, "0")}`;
const fromDayKey = (key) => { const [year, month, day] = key.split("-").map(Number); return new Date(year, month - 1, day); };
const today = new Date();
const todayKey = dayKey(today);
const formatMonth = (date) => new Intl.DateTimeFormat(undefined, { month: "long", year: "numeric" }).format(date);
const formatLongDate = (date) => new Intl.DateTimeFormat(undefined, { weekday: "long", month: "long", day: "numeric" }).format(date);
const formatShortDay = (date) => new Intl.DateTimeFormat(undefined, { weekday: "short" }).format(date).toUpperCase();
const escapeHTML = (value) => String(value).replace(/[&<>"']/g, (char) => ({ "&": "&amp;", "<": "&lt;", ">": "&gt;", '"': "&quot;", "'": "&#039;" })[char]);
const displayPlant = (plant) => plant === "all" ? "All plants" : plant === "snake" ? "Snake plant" : "Monstera";
const defaultSchedules = () => {
  const make = (offset, plant, time) => { const date = new Date(today); date.setDate(date.getDate() + offset); return { id: `${dayKey(date)}-${plant}-${time}`, date: dayKey(date), plant, time }; };
  return [make(1, "monstera", "08:00"), make(3, "all", "07:30"), make(5, "snake", "18:00")];
};
let schedules;
try { schedules = JSON.parse(localStorage.getItem("plantx-schedules")) || defaultSchedules(); } catch { schedules = defaultSchedules(); }
let autoEnabled = localStorage.getItem("plantx-auto") !== "false";
let calendarCursor = new Date(today.getFullYear(), today.getMonth(), 1);
let selectedDate = todayKey;
let toastTimer;
let waterTimer;
let wateringDuration = Number(localStorage.getItem("plantx-duration")) || 10;

const saveSchedules = () => { try { localStorage.setItem("plantx-schedules", JSON.stringify(schedules)); } catch {} };
const showToast = (message) => {
  $("#toast-message").textContent = message;
  $("#toast").classList.add("show");
  clearTimeout(toastTimer);
  toastTimer = setTimeout(() => $("#toast").classList.remove("show"), 2800);
};
const setPage = (page) => {
  const isSchedule = page === "schedule";
  $("#dashboard-page").classList.toggle("active", !isSchedule);
  $("#schedule-page").classList.toggle("active", isSchedule);
  $$('[data-page-link]').forEach((button) => button.classList.toggle("active", button.dataset.pageLink === page));
  $("#breadcrumb-current").textContent = isSchedule ? "Schedule" : "Overview";
  if (isSchedule) renderCalendar();
  window.scrollTo({ top: 0, behavior: "smooth" });
};
const refreshAuto = () => {
  const toggle = $("#auto-toggle");
  toggle.classList.toggle("is-on", autoEnabled);
  toggle.setAttribute("aria-checked", String(autoEnabled));
  $("#auto-state-text").textContent = autoEnabled ? "Automatic mode is on" : "Automatic mode is off";
  $("#schedule-auto-status").textContent = autoEnabled ? "Auto on" : "Auto off";
  localStorage.setItem("plantx-auto", String(autoEnabled));
};
const sortedSchedules = () => [...schedules].sort((a, b) => a.date.localeCompare(b.date) || a.time.localeCompare(b.time));
const renderUpcoming = () => {
  const future = sortedSchedules().filter((item) => item.date >= todayKey).slice(0, 3);
  $("#schedule-count").textContent = String(schedules.length).padStart(2, "0");
  $("#schedule-total").textContent = schedules.length;
  $("#upcoming-list").innerHTML = future.length ? future.map((item) => {
    const date = fromDayKey(item.date);
    return `<div class="upcoming-row"><div class="upcoming-day"><strong>${date.getDate()}</strong><small>${formatShortDay(date)}</small></div><div class="upcoming-details"><strong>${escapeHTML(displayPlant(item.plant))}</strong><small>${item.date === todayKey ? "Today" : formatMonth(date)}</small></div><span class="upcoming-time">${escapeHTML(item.time)}</span></div>`;
  }).join("") : '<div class="schedule-empty">No upcoming watering yet. Add one to get started.</div>';
};
const renderCalendar = () => {
  const year = calendarCursor.getFullYear();
  const month = calendarCursor.getMonth();
  $("#calendar-month").textContent = formatMonth(calendarCursor);
  const firstDay = new Date(year, month, 1);
  const startOffset = (firstDay.getDay() + 6) % 7;
  const mondayStart = new Date(year, month, 1 - startOffset);
  const labels = ["MON", "TUE", "WED", "THU", "FRI", "SAT", "SUN"];
  let markup = labels.map((label) => `<div class="weekday" role="columnheader">${label}</div>`).join("");
  for (let index = 0; index < 42; index += 1) {
    const date = new Date(mondayStart); date.setDate(mondayStart.getDate() + index);
    const key = dayKey(date);
    const dayItems = schedules.filter((item) => item.date === key);
    const classes = ["calendar-day", date.getMonth() !== month ? "outside" : "", key === todayKey ? "today" : "", key === selectedDate ? "selected" : ""].filter(Boolean).join(" ");
    const dots = dayItems.slice(0, 3).map((item) => `<i class="${item.plant === "snake" ? "dot-snake" : item.plant === "all" ? "dot-all" : ""}"></i>`).join("");
    markup += `<button class="${classes}" role="gridcell" aria-label="${escapeHTML(formatLongDate(date))}${dayItems.length ? `, ${dayItems.length} watering ${dayItems.length === 1 ? "event" : "events"}` : ""}" data-date="${key}"><span class="day-number">${date.getDate()}</span>${dots ? `<span class="day-dots">${dots}</span>` : ""}</button>`;
  }
  $("#calendar-grid").innerHTML = markup;
  $$(".calendar-day", $("#calendar-grid")).forEach((button) => button.addEventListener("click", () => { selectedDate = button.dataset.date; renderCalendar(); }));
  renderSelectedDay();
};
const renderSelectedDay = () => {
  const date = fromDayKey(selectedDate);
  $("#selected-date-title").textContent = selectedDate === todayKey ? "Today" : new Intl.DateTimeFormat(undefined, { weekday: "long" }).format(date);
  $("#selected-date-sub").textContent = formatLongDate(date);
  const entries = sortedSchedules().filter((item) => item.date === selectedDate);
  $("#selected-day-events").innerHTML = entries.length ? entries.map((item) => `<div class="day-event ${item.plant === "snake" ? "event-snake" : item.plant === "all" ? "event-all" : ""}"><div><strong>${escapeHTML(displayPlant(item.plant))}</strong><small>${escapeHTML(item.time)} · Scheduled watering</small></div><button class="event-remove" data-remove-schedule="${escapeHTML(item.id)}" aria-label="Remove ${escapeHTML(displayPlant(item.plant))} schedule">×</button></div>`).join("") : '<div class="no-events">Nothing planned for this day. Add a watering and keep your garden on track.</div>';
  $$('[data-remove-schedule]', $("#selected-day-events")).forEach((button) => button.addEventListener("click", () => {
    schedules = schedules.filter((item) => item.id !== button.dataset.removeSchedule);
    saveSchedules(); renderUpcoming(); renderCalendar(); showToast("Watering removed from your schedule");
  }));
};
const openScheduleDialog = (date = selectedDate) => {
  const input = $("#schedule-date");
  input.value = date < todayKey ? todayKey : date;
  $("#schedule-dialog").showModal();
};
const runWatering = (plant = "all") => {
  const button = $("#water-manually");
  const label = $("#water-manually span");
  const originalLabel = "Water now";
  const targets = plant === "all" ? ["monstera", "snake"] : [plant];
  $$("[data-water-plant]").forEach((control) => control.classList.toggle("watering", targets.includes(control.dataset.waterPlant)));
  if (plant === "all") { button.disabled = true; button.classList.add("watering-active"); label.textContent = "Watering…"; }
  targets.forEach((target) => {
    const current = Number(($(`#${target}-moisture-label`).textContent || "0").replace("%", ""));
    const updated = Math.min(100, current + 12);
    $(`#${target}-moisture-label`).textContent = `${updated}%`;
    $(`#${target}-moisture`).style.width = `${updated}%`;
  });
  showToast(plant === "all" ? `Watering all plants · ${wateringDuration}s pump setting` : `Watering ${displayPlant(plant)} · ${wateringDuration}s pump setting`);
  clearTimeout(waterTimer);
  waterTimer = setTimeout(() => {
    button.disabled = false; button.classList.remove("watering-active"); label.textContent = originalLabel;
    $$("[data-water-plant]").forEach((control) => control.classList.remove("watering"));
    if (plant === "all") showToast("Watering complete — your plants are refreshed");
  }, Math.min(wateringDuration, 8) * 1000);
};

$("#top-date").textContent = new Intl.DateTimeFormat(undefined, { month: "short", day: "numeric" }).format(today);
// Keep the heading date current without hard-coding a calendar date into the interface.
$("#dashboard-page .page-heading .eyebrow").textContent = new Intl.DateTimeFormat(undefined, { weekday: "long", month: "long", day: "numeric" }).format(today).toUpperCase();
refreshAuto();
renderUpcoming();
renderCalendar();

$$('[data-page-link]').forEach((button) => button.addEventListener("click", (event) => { event.preventDefault(); setPage(button.dataset.pageLink); }));
$("#auto-toggle").addEventListener("click", () => { autoEnabled = !autoEnabled; refreshAuto(); showToast(autoEnabled ? "Automatic watering is on" : "Automatic watering is off"); });
$("#water-manually").addEventListener("click", () => runWatering("all"));
$("#water-all").addEventListener("click", () => runWatering("all"));
$$("[data-water-plant]").forEach((button) => button.addEventListener("click", () => runWatering(button.dataset.waterPlant)));
$$('[data-add-schedule]').forEach((button) => button.addEventListener("click", () => openScheduleDialog()));
$$('[data-open-setup]').forEach((button) => button.addEventListener("click", () => {
  $("#info-eyebrow").textContent = "DEVICE CONNECTION";
  $("#info-title").textContent = "Connect your ESP32";
  $("#info-description").textContent = "This interface is currently in demo mode. To control real hardware, connect the app actions to an HTTP endpoint served by your ESP32.";
  $("#info-dialog").showModal();
}));
$$('[data-scroll-plants]').forEach((button) => button.addEventListener("click", () => { setPage("dashboard"); setTimeout(() => $("#plants-section").scrollIntoView({ behavior: "smooth", block: "center" }), 60); }));
$$('[data-open-threshold]').forEach((button) => button.addEventListener("click", () => { $("#info-eyebrow").textContent = "SOIL MOISTURE TARGET"; $("#info-title").textContent = "Set your plant’s comfort zone"; $("#info-description").textContent = "Automatic watering is currently set to water when the soil sensor reads below 35% moisture. Tune this threshold in your ESP32 firmware when you connect your controller."; $("#info-dialog").showModal(); }));
$$('[data-duration]').forEach((button) => button.addEventListener("click", () => {
  $("#duration-select").value = String(wateringDuration);
  $("#duration-dialog").showModal();
}));
$("#duration-form").addEventListener("submit", (event) => {
  event.preventDefault();
  wateringDuration = Number($("#duration-select").value);
  localStorage.setItem("plantx-duration", String(wateringDuration));
  $(".manual-card .control-foot .auto-state span").textContent = `Default duration: ${wateringDuration} sec`;
  $("#duration-dialog").close();
  showToast(`Manual watering set to ${wateringDuration} seconds`);
});
$("#schedule-form").addEventListener("submit", (event) => {
  event.preventDefault();
  const plant = $("#schedule-plant").value;
  const date = $("#schedule-date").value;
  const time = $("#schedule-time").value;
  if (!date || !time) return;
  schedules.push({ id: `${date}-${plant}-${time}-${Date.now()}`, date, plant, time });
  selectedDate = date;
  const selected = fromDayKey(date);
  calendarCursor = new Date(selected.getFullYear(), selected.getMonth(), 1);
  saveSchedules(); renderUpcoming(); renderCalendar(); $("#schedule-dialog").close(); showToast(`Added ${displayPlant(plant)} to your schedule`);
});
$("#prev-month").addEventListener("click", () => { calendarCursor = new Date(calendarCursor.getFullYear(), calendarCursor.getMonth() - 1, 1); renderCalendar(); });
$("#next-month").addEventListener("click", () => { calendarCursor = new Date(calendarCursor.getFullYear(), calendarCursor.getMonth() + 1, 1); renderCalendar(); });
$("#calendar-today").addEventListener("click", () => { calendarCursor = new Date(today.getFullYear(), today.getMonth(), 1); selectedDate = todayKey; renderCalendar(); });
$$('dialog').forEach((dialog) => dialog.addEventListener("click", (event) => { if (event.target === dialog) dialog.close(); }));
$$('[data-duration]').forEach((button) => button.setAttribute("aria-label", "Change manual watering duration"));
$(".manual-card .control-foot .auto-state span").textContent = `Default duration: ${wateringDuration} sec`;

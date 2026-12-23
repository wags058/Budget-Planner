package org.budgetplanner.app;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.text.NumberFormat;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;

final class BudgetData {
    static final long MAX_CENTS = 99999999999L;

    static JSONObject parse(String text) throws JSONException {
        JSONObject data = new JSONObject(text);
        if (data.getInt("version") != 1) throw new JSONException("Unsupported budget format.");
        data.getJSONObject("settings");
        Set<String> ids = new HashSet<>();
        for (String page : new String[]{"bills", "income"}) {
            for (JSONObject group : objects(groups(data, page))) {
                if (group.getString("id").isEmpty() || !ids.add(group.getString("id")))
                    throw new JSONException("Invalid category identity.");
                String name = group.getString("name");
                if (!group.has("excludeFromTotal"))
                    group.put("excludeFromTotal", name.trim().equalsIgnoreCase("Irregular " + page));
                for (JSONObject row : objects(group.getJSONArray("rows"))) {
                    if (row.getString("id").isEmpty() || !ids.add(row.getString("id")))
                        throw new JSONException("Invalid entry identity.");
                    row.getString("name");
                    BigDecimal cents = new BigDecimal(row.get("amountCents").toString());
                    if (cents.scale() > 0 && cents.stripTrailingZeros().scale() > 0)
                        throw new JSONException("Invalid amount.");
                    if (cents.signum() < 0 || cents.compareTo(BigDecimal.valueOf(MAX_CENTS)) > 0)
                        throw new JSONException("Invalid amount.");
                }
            }
        }
        return data;
    }

    static JSONArray groups(JSONObject data, String page) throws JSONException {
        return data.getJSONObject("pages").getJSONArray(page);
    }

    static List<JSONObject> objects(JSONArray array) throws JSONException {
        List<JSONObject> list = new ArrayList<>();
        for (int i = 0; i < array.length(); i++) list.add(array.getJSONObject(i));
        return list;
    }

    static JSONObject find(JSONArray array, String id) throws JSONException {
        for (JSONObject object : objects(array)) if (id.equals(object.optString("id"))) return object;
        return null;
    }

    static long groupTotal(JSONObject group) throws JSONException {
        long sum = 0;
        for (JSONObject row : objects(group.getJSONArray("rows"))) sum += row.getLong("amountCents");
        return sum;
    }

    static long pageTotal(JSONArray groups) throws JSONException {
        long sum = 0;
        for (JSONObject group : objects(groups)) {
            if (!group.optBoolean("excludeFromTotal")) sum += groupTotal(group);
        }
        return sum;
    }

    static Map<String, Long> accountTotals(JSONArray groups) throws JSONException {
        Map<String, Long> totals = new TreeMap<>();
        for (JSONObject group : objects(groups)) {
            if (group.optBoolean("excludeFromTotal")) continue;
            for (JSONObject row : objects(group.getJSONArray("rows"))) {
                String method = row.optString("method").trim();
                if (method.isEmpty()) continue;
                String key = method.split("\\s+", 2)[0].toLowerCase(Locale.ROOT);
                key = key.substring(0, 1).toUpperCase(Locale.ROOT) + key.substring(1);
                totals.put(key, totals.getOrDefault(key, 0L) + row.getLong("amountCents"));
            }
        }
        return totals;
    }

    static String money(long cents) {
        return NumberFormat.getCurrencyInstance(Locale.US).format(BigDecimal.valueOf(cents, 2));
    }

    static long amount(String value) {
        BigDecimal dollars = new BigDecimal(value.trim().replace("$", "").replace(",", ""));
        if (dollars.signum() < 0 || dollars.compareTo(BigDecimal.valueOf(MAX_CENTS, 2)) > 0)
            throw new NumberFormatException("Enter a valid nonnegative amount.");
        return dollars.setScale(2, RoundingMode.HALF_EVEN).movePointRight(2).longValueExact();
    }

    static JSONObject newGroup(String name) throws JSONException {
        return new JSONObject().put("id", UUID.randomUUID().toString())
                .put("name", name).put("rows", new JSONArray()).put("excludeFromTotal", false);
    }

    static JSONObject newRow() throws JSONException {
        return new JSONObject().put("id", UUID.randomUUID().toString()).put("name", "")
                .put("amountCents", 0L).put("method", "").put("due", "").put("color", "#ffffff");
    }

    static String pretty(JSONObject data) throws JSONException { return data.toString(2) + "\n"; }

    static boolean same(JSONObject a, JSONObject b) { return equal(a, b); }

    private static boolean equal(Object a, Object b) {
        if (a == b) return true;
        if (a == null || b == null) return false;
        if (a instanceof JSONObject && b instanceof JSONObject) {
            JSONObject x = (JSONObject)a, y = (JSONObject)b;
            if (x.length() != y.length()) return false;
            Iterator<String> keys = x.keys();
            while (keys.hasNext()) {
                String key = keys.next();
                if (!y.has(key) || !equal(x.opt(key), y.opt(key))) return false;
            }
            return true;
        }
        if (a instanceof JSONArray && b instanceof JSONArray) {
            JSONArray x = (JSONArray)a, y = (JSONArray)b;
            if (x.length() != y.length()) return false;
            for (int i = 0; i < x.length(); i++) if (!equal(x.opt(i), y.opt(i))) return false;
            return true;
        }
        if (a instanceof Number && b instanceof Number)
            return new BigDecimal(a.toString()).compareTo(new BigDecimal(b.toString())) == 0;
        return a.equals(b);
    }

    static boolean delete(JSONArray array, String id) throws JSONException {
        for (int i = 0; i < array.length(); i++) {
            if (id.equals(array.getJSONObject(i).optString("id"))) {
                array.remove(i);
                return true;
            }
        }
        return false;
    }

    private static JSONArray array(List<JSONObject> values) {
        JSONArray result = new JSONArray();
        for (JSONObject value : values) result.put(value);
        return result;
    }

    static boolean moveRow(JSONObject data, String page, String sourceId, String rowId,
                           String targetId, String beforeId, boolean after) throws JSONException {
        JSONArray groups = groups(data, page);
        JSONObject source = find(groups, sourceId), target = find(groups, targetId);
        if (source == null || target == null || rowId.equals(beforeId)) return false;
        List<JSONObject> sourceRows = objects(source.getJSONArray("rows"));
        JSONObject row = find(source.getJSONArray("rows"), rowId);
        if (row == null) return false;
        int original = sourceRows.indexOf(row);
        sourceRows.remove(row);
        List<JSONObject> targetRows = sourceId.equals(targetId) ? sourceRows : objects(target.getJSONArray("rows"));
        int index = targetRows.size();
        for (int i = 0; i < targetRows.size(); i++) {
            if (targetRows.get(i).getString("id").equals(beforeId)) {
                index = i + (after ? 1 : 0);
                break;
            }
        }
        if (sourceId.equals(targetId) && original == index) return false;
        targetRows.add(index, row);
        if (!sourceId.equals(targetId)) source.put("rows", array(sourceRows));
        target.put("rows", array(targetRows));
        return true;
    }

    static boolean moveGroup(JSONObject data, String page, String sourceId, String targetId,
                             boolean after) throws JSONException {
        if (sourceId.equals(targetId)) return false;
        JSONArray groups = groups(data, page);
        JSONObject source = find(groups, sourceId), target = find(groups, targetId);
        if (source == null || target == null) return false;
        List<JSONObject> ordered = objects(groups);
        int original = ordered.indexOf(source);
        ordered.remove(source);
        int index = ordered.indexOf(target) + (after ? 1 : 0);
        if (index == original) return false;
        ordered.add(index, source);
        data.getJSONObject("pages").put(page, array(ordered));
        return true;
    }
}

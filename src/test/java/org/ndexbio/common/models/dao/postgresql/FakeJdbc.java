package org.ndexbio.common.models.dao.postgresql;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.sql.Array;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * A scripted JDBC connection for DAO unit tests.
 *
 * <p>A test registers the rows that queries return, keyed by fragments of their SQL, then inspects the
 * statements the DAO issued and the values it bound. Rows are matched by content rather than by
 * position, so a test states what it cares about — "the validation query finds this id" — without
 * pinning the order or number of the statements around it.</p>
 *
 * <p>It executes no SQL. It can show <em>which</em> statements a DAO issues, in what order and with
 * what binds; whether those statements do the right thing in Postgres is covered by the integration
 * tests under {@code docker/test}.</p>
 */
final class FakeJdbc {

	/** One statement the DAO prepared, with the values it bound by 1-based index. */
	record Issued(String sql, Map<Integer, Object> binds) {

		boolean contains(String... fragments) {
			for (String f : fragments) {
				if (!sql.contains(f))
					return false;
			}
			return true;
		}

		/** The elements of an array-valued bind, e.g. the ids behind {@code = ANY(?)}. */
		List<Object> arrayBind(int index) {
			return Arrays.asList((Object[]) binds.get(index));
		}
	}

	private record Rule(String[] fragments, Object[][] rows) {}

	private final List<Rule> rules = new ArrayList<>();
	private final List<Issued> issued = new ArrayList<>();
	private int commits;

	/**
	 * Queries whose SQL contains every one of {@code fragments} return {@code rows}. The first
	 * registered rule that matches wins; a query matching no rule returns no rows.
	 */
	FakeJdbc rows(String[] fragments, Object[]... rows) {
		rules.add(new Rule(fragments, rows));
		return this;
	}

	FakeJdbc rows(String fragment, Object[]... rows) {
		return rows(new String[] { fragment }, rows);
	}

	static Object[] row(Object... columns) {
		return columns;
	}

	/** Every statement prepared so far, in order. */
	List<Issued> issued() {
		return issued;
	}

	/** The statements whose SQL contains every one of {@code fragments}, in order. */
	List<Issued> issued(String... fragments) {
		List<Issued> matches = new ArrayList<>();
		for (Issued i : issued) {
			if (i.contains(fragments))
				matches.add(i);
		}
		return matches;
	}

	/** How many times the DAO committed the connection. */
	int commits() {
		return commits;
	}

	/** Position of the first statement containing every fragment, or -1. */
	int indexOf(String... fragments) {
		for (int i = 0; i < issued.size(); i++) {
			if (issued.get(i).contains(fragments))
				return i;
		}
		return -1;
	}

	Connection connection() {
		return proxy(Connection.class, (p, m, args) -> {
			switch (m.getName()) {
				case "prepareStatement":
					return statement((String) args[0]);
				case "commit":
					commits++;
					return null;
				case "createArrayOf":
					Object[] elements = (Object[]) args[1];
					return proxy(Array.class, (p2, m2, a2) ->
							"getArray".equals(m2.getName()) ? elements : defaultValue(m2));
				default:
					return defaultValue(m);
			}
		});
	}

	private PreparedStatement statement(String sql) {
		Map<Integer, Object> binds = new LinkedHashMap<>();
		issued.add(new Issued(sql, binds));
		return proxy(PreparedStatement.class, (p, m, args) -> {
			String name = m.getName();
			if ("executeQuery".equals(name))
				return resultSet(rowsFor(sql));
			if ("executeUpdate".equals(name))
				return 1;
			if ("setArray".equals(name)) {
				binds.put((Integer) args[0], args[1] == null ? null : ((Array) args[1]).getArray());
				return null;
			}
			if (name.startsWith("set") && args != null && args.length >= 2 && args[0] instanceof Integer) {
				binds.put((Integer) args[0], args[1]);
				return null;
			}
			return defaultValue(m);
		});
	}

	private Object[][] rowsFor(String sql) {
		for (Rule r : rules) {
			boolean all = true;
			for (String f : r.fragments()) {
				if (!sql.contains(f)) {
					all = false;
					break;
				}
			}
			if (all)
				return r.rows();
		}
		return new Object[0][];
	}

	private static ResultSet resultSet(Object[][] rows) {
		int[] cursor = { -1 };
		return proxy(ResultSet.class, (p, m, args) -> {
			String name = m.getName();
			if ("next".equals(name))
				return ++cursor[0] < rows.length;
			if (name.startsWith("get") && args != null && args.length == 1 && args[0] instanceof Integer) {
				Object value = rows[cursor[0]][(Integer) args[0] - 1];
				return value == null ? defaultValue(m) : value;
			}
			if (name.startsWith("get") && args != null && args.length == 1 && args[0] instanceof String)
				throw new UnsupportedOperationException(
						"FakeJdbc rows are positional; " + name + "(\"" + args[0] + "\") is not supported");
			return defaultValue(m);
		});
	}

	@SuppressWarnings("unchecked")
	private static <T> T proxy(Class<T> type, InvocationHandler handler) {
		return (T) Proxy.newProxyInstance(FakeJdbc.class.getClassLoader(), new Class<?>[] { type }, handler);
	}

	/** What an unscripted call returns: zero or false for primitives, null for everything else. */
	private static Object defaultValue(Method m) {
		Class<?> t = m.getReturnType();
		if (t == boolean.class)
			return false;
		if (t == int.class)
			return 0;
		if (t == long.class)
			return 0L;
		if (t == double.class)
			return 0d;
		if (t == float.class)
			return 0f;
		if (t == short.class)
			return (short) 0;
		if (t == byte.class)
			return (byte) 0;
		return null;
	}
}

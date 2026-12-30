package org.metricshub.engine.strategy.command;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.Mockito.lenient;

import java.util.function.UnaryOperator;
import org.metricshub.engine.extension.ICommandTransportExtension;
import org.metricshub.engine.extension.IProtocolExtension;

/**
 * Makes a mocked extension run commands.
 */
public class CommandTransportMock {

	/**
	 * @param extension A mock that also implements {@link ICommandTransportExtension}
	 * @param outputs   Gives the output of a command line, <code>null</code> when the command does not run
	 */
	public static void answer(final IProtocolExtension extension, final UnaryOperator<String> outputs) {
		try {
			lenient().when(((ICommandTransportExtension) extension).openCommandTransport(any(), anyBoolean()))
				.thenReturn(new CommandTransport() {
					@Override
					public CommandSettings settings() {
						return null;
					}

					@Override
					public String execute(final Command command) {
						return outputs.apply(command.line());
					}
				});
		} catch (Exception e) {
			throw new IllegalStateException(e);
		}
	}
}

The repository at {root} is a checkout of the project spring-framework. Work only with this checkout.

An application has one configuration class with the annotation `@EnableWebMvc` and one controller class. Which implementations of `resolveArgument` can run when the `DispatcherServlet` of this application calls a method of the controller for a request?

Conventions:
- Only code that is in this repository is part of the answer. Code of a dependency outside this repository is not. Test code, example code and generated files are not, unless the task names them. Code that only tests use is test code.
- What the task says is true: a program, an input or a setting that the task names exists as the task says. A setting is a value that a configuration file, an option or a flag gives to the program at its start. Each other setting has the value that this checkout gives it, or it is not set. The environment does not change a setting. A configuration file that this checkout does not hold does not exist.
- A thing that neither the task nor this checkout fixes can have each value: an input, the state of the machine, the environment, an optional dependency. A value that a client sends to the program is an input, also where the program has a default for it. Do not decide a condition by such a value. A thing counts when the code permits it.
- Follow what the language, its run time and the libraries of the project really do when the program runs, also where the source does not show it as a plain call or a plain assignment. A call that they make into code of this repository is a call. A constructor is a function. A constructor has a line only where the source writes its parameter list: in a declaration of its own or in the declaration of its type. Another function whose code the source does not write has the line where the source writes its name, and no line where the source writes its name nowhere. Code that runs only to load a class at its first use does not count. Code that the compiler makes for a class is code of that class. Code that a class inherits is code of the class that declares it. Code of a user of the project uses only the interface that the project exports or documents for it.
- A value is still the same value after a copy, a conversion or a change of its form, and as a part of a larger value. A value that the code computes from other values comes from each of them. It is not the same value after the code only compares it, selects by it, counts it or makes a hash of it. A value that the code puts into a field, a collection, a cache, a file or a database comes out at each read of the same place. A value that a client or another service sends back is a new input.
- Give each line one time.

Answer with the declaration line of each such function or method: the line that holds its name. For a function with no name, give the line where it starts.

Answer with JSON only: {"sites": ["<path relative to the repository root>:<line number>", ...]}

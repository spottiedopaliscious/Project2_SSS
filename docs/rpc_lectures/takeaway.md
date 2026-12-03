# Chapter 4 — Communication

*Maarten van Steen and Andrew S. Tanenbaum, [Distributed Systems, 4th ed., version 03](ch4%20rpc.pdf), pp. 182–246. Page numbers below are the printed book pages.*

Processes on different machines normally have separate memory. To share information, one process has to turn it into a message and send it to the other. The chapter builds three ways to think about that exchange. **RPC** makes it feel like calling a function. **Message-oriented communication** makes sending and receiving explicit. **Multicast** deals with getting one piece of information to a group.

## 4.1 Foundations · pp. 183–192

### 4.1.1 Layered protocols

A **protocol** is the shared rulebook for an exchange. It defines what the bits mean and how each side should respond. A **service** is the capability a layer offers. Its **interface** is the set of operations the layer above can call to use it. For example, an app can ask the transport layer to send bytes. The two transport implementations then follow their own protocol to make that happen.

A **connection-oriented** service sets up a connection first and releases it when the exchange ends, like a phone call. A **connectionless** service lets the sender submit a message immediately, like dropping a letter in a mailbox. Connection setup and delivery guarantees are separate properties.

The **OSI reference model** divides the problem into seven jobs. From the bottom up:

| Layer | Job |
| --- | --- |
| Physical | Represents bits as signals and moves them over a medium. |
| Data link | Groups bits into **frames** and checks for errors across one link. A **checksum** is a value computed from the frame so the receiver can check whether it changed. |
| Network | Routes **packets**, the network layer's units of data, across multiple links. IP routes each packet independently. |
| Transport | Gives processes an end-to-end communication service. TCP offers an ordered, reliable byte stream. UDP offers connectionless datagrams, or individually sent units of data. SCTP preserves message boundaries. RTP defines formats and monitoring for real-time data, with delivery guarantees outside its scope. |
| Session | Organizes a conversation between applications. A checkpoint lets a long transfer resume from a saved point. |
| Presentation | Defines how to represent data so different machines can interpret it the same way. RPC marshaling will need this idea. |
| Application | Covers protocols used for work such as web access, mail and file transfer. HTTP is a protocol. A browser is software that uses it. |

As a message goes down the stack, layers can add a **header** at the front or a **trailer** at the end. On receipt, each corresponding layer reads and removes its own information. The OSI model describes the jobs. A **protocol stack** is the actual collection of protocols doing those jobs. For example, TCP can use connectionless IP and still provide an ordered stream by tracking sequence, handling loss and reassembling the data.

**Middleware** gives applications reusable services above basic networking. The chapter's adapted model puts it between applications and the operating system's communication services. Examples include DNS for looking up addresses by name, authentication for proving identity, and authorization for checking what that identity may access. A distributed commit protocol provides **atomicity** (everyone carries out the operation or nobody does). Distributed locking protects a shared resource from simultaneous access. RPC and reliable multicast are communication services at the same higher level.

### 4.1.2 Types of communication

Two independent questions explain most of the choices later in the chapter.

- **How long does the system keep the message?** Persistent communication keeps it pending for delivery even if the applications stop. Think of mail sitting on a server until someone checks it. Transient communication uses temporary storage as needed and can discard a message it cannot deliver.
- **When can the sender continue?** With asynchronous communication, it continues after submitting the message. With synchronous communication, it waits for a particular milestone. That might be the middleware taking responsibility, the recipient getting the message, or the recipient finishing the work and replying.

So a persistent queue can briefly make a sender wait for submission to be accepted, even when the recipient will read the message much later. A traditional RPC normally ties the wait to the result.

## 4.2 Remote procedure call · pp. 192–207

### 4.2.1 Basic RPC operation

A **remote procedure call (RPC)** runs a procedure in another process through an interface that looks like a local call. This is **access transparency**. The caller uses the same style of operation even though the work happens elsewhere.

Take the book's `append(data, dbList)` example. In the local case, **call by value** gives the procedure a copy of `data`. Updating that copy leaves the original alone. A **reference** lets the procedure find the same list that the caller uses. **Copy/restore** gives the procedure a copy, then writes the changed copy back at the end. If two parameters refer to the same original, they can behave differently because two separate copies may be changed and written back.

How can a remote call look the same? A **stub** is glue code that speaks both function calls and messages.

1. The client calls its local stub. The stub packages the operation name and arguments, sends the request and waits.
2. The server stub unpacks the request and calls the real procedure locally. When it returns, the stub sends back the result.
3. The client stub unpacks the reply and returns the result to the original caller.

One call in the application becomes two local calls joined by a network exchange. The call syntax hides that exchange. The processes still have separate memory and can fail independently. If the reply goes missing, the caller may have no way to tell whether `append` ran. The chapter introduces that issue and leaves fault handling for Chapter 8.

### 4.2.2 Parameter passing

**Marshaling** turns a call's arguments or result into a format suitable for sending. **Unmarshaling** reconstructs them on receipt. Both sides need to agree on the types, layout and encoding. For example, take the two-byte value `0x1234`. Big endian puts the most significant byte first (`12 34`). Little endian puts it last (`34 12`). An agreed format lets each machine convert between the same transmitted bytes and its own representation. The book's Python example makes this step visible by serializing the `(APPEND, data, dbList)` tuple and the reply with `pickle`.

Wait, why can't I send the list's pointer? An **address space** is the set of memory addresses a process can use. An address that points to my list in one process has no shared meaning in another. I can send a copy of the list and, if necessary, restore it from the changed copy returned by the server. With a read-only argument, there is nothing to restore. Large or nested objects can make copying costly.

A **global reference** gives both processes a way to identify and use the same resource. In the chapter's remote-object example, a local object is sent as a copy, while a remote object can stay where it is and have its reference copied. The distinction is what was copied. Two independent lists result from copying the list itself. Two handles to the same list result from copying its remote reference. A usable client stub can also serve as the reference if the receiving process has what it needs to use the stub.

### 4.2.3 RPC-based application support

An **Interface Definition Language (IDL)** describes what the server exposes, including procedure names and argument and result types. A tool can generate compatible client and server stubs from that contract. The RPC protocol also needs rules for how values are arranged and encoded in messages and how those messages are exchanged. For example, an array can be sent as a length followed by that many integers. The length tells the server how many values to read. A shared protocol lets the two sides be written in different languages. The runtime library connects the stubs to the middleware, and the server developer still supplies the procedure body.

The other route is **language-based support**. Java's **Remote Method Invocation (RMI)** lets one Java virtual machine call a method on an object managed by another. The chapter's Python RPyC example exposes selected methods on a list service. The client calls those methods through a connection, and the example list's lifetime is tied to that connection.

### 4.2.4 Variations on RPC

| Form | What the caller waits for |
| --- | --- |
| Traditional RPC | The server's result. |
| Asynchronous RPC, as named here | An early acknowledgment that the server accepted the request. The work can finish later. |
| Deferred synchronous RPC | Acceptance first, then a later result. A **callback** is a function run when the result arrives. The client can also **poll**, or ask periodically if the result is ready. |
| One-way RPC | Only submission on the client side. The client has no server acknowledgment to tell it the request arrived. |
| Multicast RPC | One request goes to several servers. The caller can use the first reply, wait for a majority to agree, or combine partial results, depending on why it contacted the group. |

The chapter uses *asynchronous communication* broadly in §4.1.2. Its named *asynchronous RPC* here still waits for acceptance. Keep track of which event a reply confirms. An acceptance acknowledgment arrives before the result is known.

## 4.3 Message-oriented communication · pp. 208–232

### 4.3.1 Simple transient messaging with sockets

A **socket** is an endpoint an application uses to send or receive network data. With TCP, the server creates a socket, calls `bind` to attach a local address and port, and calls `listen` to allow pending connection requests. The client calls `connect` with the server's address. The server's `accept` gives it a new socket for talking to that client. The original socket stays available for later connections. After setup, both sides send and receive, then close their sockets.

TCP supplies a **byte stream**. It delivers ordered bytes. One read may return part of a send or bytes from several sends. An application has to decide where one message ends, such as by putting a length before its contents. The chapter's tiny socket examples use one read for a short request or reply, which leaves this detail implicit. Its shared-list example also shows what a global reference looks like in practice. A `DBClient` carries the server address and list ID. Passing it to a second client lets both send updates to the same server-side list.

### 4.3.2 Advanced transient messaging

**ZeroMQ** raises the level of the socket interface. It handles connection work in the background, can queue outgoing messages locally while a peer starts and delivers whole messages. Those temporary queues are useful even in a transient system. Section 4.3.2 describes connection setup as asynchronous, and its example starts the client before the server. The comment beside `connect` in Fig. 4.21 says it blocks until connected, which conflicts with that explanation.

- **Request–reply** (`REQ`/`REP`) pairs each request with a reply. The library sends the reply back to the original requester. This gives the exchange pattern behind RPC. An RPC stub also translates that exchange into a procedure call.
- **Publish–subscribe** (`PUB`/`SUB`) sends a publication to each matching subscriber. A time server can publish `TIME` messages and interested clients can subscribe to that prefix. An earlier publication can be lost when nobody was subscribed.
- **Pipeline** (`PUSH`/`PULL`) hands each work item to one of the workers. Think of a tray of jobs with each worker taking a job. In publish–subscribe, every matching subscriber can get its own copy.

**MPI (Message-Passing Interface)** gives parallel programs a portable way to use fast interconnects. Within a known group, processes address one another by group and process identifiers. MPI is transient in the chapter's model and assumes severe failures are fatal. Its send operations differ in what completion means. `MPI_BSEND` can return once the data is copied into a local buffer. With standard `MPI_SEND`, the runtime may buffer the message or wait for a matching receive. `MPI_SSEND` waits for the receiver to participate. A nonblocking send such as `MPI_ISEND` starts the operation, and the caller checks or waits for completion before reusing the original buffer. With `MPI_ISSEND`, completion also tells the sender that the matching receive has started. `MPI_RECV` waits for a message, while `MPI_IRECV` posts the receive and lets work continue. `MPI_SENDRECV` combines a send and receive, which can be used for a request–reply exchange.

### 4.3.3 Persistent messaging and message brokers

**Message-oriented middleware (MOM)** holds messages in queues so programs can communicate even when they run at different times. Think of an order submitted overnight while the processing app is shut down. The queueing system can take responsibility for getting the message into the destination queue. Whether and when the order is processed depends on the receiver.

`PUT` submits a message. `GET` waits if needed and then removes the first available message. `POLL` checks and takes a message if available, then returns immediately either way. `NOTIFY` registers a callback for arrivals. Separate **queue managers** can store and forward messages even while both applications are offline.

A sender generally hands its message to a local queue manager. The message names a destination queue. A logical queue name can stay the same even if its network address changes. At scale, managers can send via intermediate queue routers instead of learning direct routes to everyone. This makes an **overlay**, a logical network whose links use the real network underneath.

A **message broker** helps separate applications understand one another's messages. A queue router knows where a message goes. A broker can also translate between the two applications' formats or conventions. For example, a broker can convert an amount in dollars into the integer number of cents expected by another application. A self-describing format such as XML shows which fields are present. The programs still need shared rules for what the fields mean. Brokers can also match publications to subscribers using topics. These capabilities help connect systems such as several databases that each receive part of a larger query.

### 4.3.4 AMQP and RabbitMQ

The **Advanced Message Queuing Protocol (AMQP)** specifies how messaging components communicate so implementations have common rules. The book explicitly blends pre-1.0 and 1.0 ideas. Read this section as a model for understanding the mechanisms. Version-specific behavior needs the relevant specification.

- A **connection** can carry many logical one-way **channels** over one TCP connection. A **session** pairs channels for two-way communication. A **link** connects messaging endpoints such as a producer, a consumer or a queue. The receiver grants **credits** to tell the sender how many more messages it can send on that link. This is **flow control**.
- A transfer is **unsettled** while its outcome still needs to be tracked. In the example, both ends remember it. The receiver reports its outcome after handling it, the sender settles and confirms, and then the receiver can forget the tracking state too. This lets a receiving node confirm handling at its level, beyond what a transport acknowledgment can say. If the node is a queue manager, the final consumer can still be offline.
- **Durability** concerns what can be recovered after failure. The chapter combines durable messages with nodes configured to recover their state and unsettled transfers. There is a decision about recovery at each intermediate node.
- In the book's pre-1.0 RabbitMQ example, a producer publishes to an **exchange** with a routing key. A **binding** tells the exchange which keys lead to a queue. Two queues bound to the same key each get the message. The exchange routes it and the queues store it.

## 4.4 Multicast communication · pp. 232–245

**Multicast** sends one item to a group. **Broadcast** reaches every node in the network being considered. If an overlay represents just the multicast group, a broadcast within it reaches that group. Earlier, multicast RPC used group delivery to run one call at several servers. Here the question is how to get a message to the whole group.

### 4.4.1 Application-level tree-based multicasting

An application-level **overlay** lets applications manage group membership and forwarding themselves. One overlay hop can use several physical network links. In a **tree**, each pair of nodes has one path. A **mesh** has extra edges, so a failed link can leave alternate paths. A tree can also be formed using links chosen from a mesh.

In the Chord example, a lookup assigns a group ID to a responsible node, which becomes the root. A join request travels toward that root. Each node on the way records the previous node as its child, until it reaches a node already in the tree. That connects the new branch. To multicast, the sender sends toward the root, and the message then travels down the branches. Some nodes are there solely to help forward.

A tree that looks tidy on paper can be costly underneath. **Link stress** counts how many copies cross a physical link for the same multicast. **Stretch**, or **relative delay penalty**, divides overlay-path delay by underlying-path delay for a pair of nodes. The book's `73 / 47 ≈ 1.55` means the overlay path takes about 55% longer for that pair. **Tree cost** measures the aggregate cost of the tree's links. That adds up network work. The time until the last receiver gets the message depends on the paths from the source.

A **rendezvous node** can give a newcomer a list of possible parents. Putting everyone directly under the source gives short paths but can overload it. A **switch-tree** lets nodes choose better parents later, subject to a limit on each parent's children. A node cannot choose its own descendant because that would create a loop. The example repairs a lost parent by attaching to the root and optimizing again later.

### 4.4.2 Flooding-based multicasting

**Flooding** forwards the first copy of a message to all neighbors except the one it came from. Each node remembers which messages it has already forwarded so duplicate copies stop there. This uses the existing links without building a multicast tree first. Extra connections give the message alternative paths, and they also generate redundant transmissions. With `N` nodes, a tree takes `N − 1` sends. On a fully connected overlay, the number grows roughly as `N²`.

**Probabilistic flooding** gives each eligible forwarding decision a chance `p` of going ahead. Fewer sends mean less traffic. A low-degree node may miss the message if all its neighbors skip it. A random-graph model illustrates the trade-off by treating each potential link as present with a fixed probability. That probability describes the network. The forwarding probability describes what a node does on an existing link.

**Structured overlays** can use their shape to avoid duplicates. In a **hypercube**, each edge flips one bit of a node's binary ID. Tag the message with the position of that bit, then forward only along larger positions. Each destination can be reached by flipping just the differing bits in increasing order. In a **Chord ring**, the source delegates disjoint intervals of IDs and each recipient subdivides its own interval. Both examples reach all `N` nodes in `N − 1` sends.

### 4.4.3 Gossip-based data dissemination

**Gossip**, also called **epidemic dissemination**, spreads updates through repeated contacts between peers. A **peer** is another participating node. Each node uses local information, so there is no central scheduler. The chapter assumes one writer per data item to avoid conflicting writes and assumes versions or timestamps distinguish old data from new. A **susceptible** node lacks an update, an **infected** node has it and is willing to share, and a **removed** node has it but no longer spreads it.

- **Anti-entropy** has nodes periodically choose a random peer to exchange updates. In **push**, the initiator offers updates. In **pull**, it requests newer ones. In **push–pull**, they do both. Pull is especially helpful near the end. If almost everyone already has the update, an uninformed node that asks a random peer is likely to find it. In the chapter's model, the number of rounds grows roughly as the logarithm of the number of nodes. In each round, each node initiates one exchange.
- **Rumor spreading** pushes an update until a node encounters a peer who already knows it. Each such encounter gives the sender some chance of losing interest and stopping. This cuts repeated contacts but can leave a fraction of nodes uninformed. Anti-entropy keeps checking, giving missed updates more opportunities to spread.
- **Directional gossip** favors certain contacts. For example, a node with few links may bridge to another part of the network, so reaching it early can help. The chapter's random-contact model also assumes nodes can sample peers across the system. It defers how to approximate that in a large system to its later discussion of a **peer-sampling service**.
- **Deleting data** needs an update of its own. If a node simply erases an item, an old copy arriving later can look new. A versioned deletion record, called a **death certificate**, makes that old copy obsolete. Certificates can be cleaned up once a known propagation bound has passed. A few nodes can keep **dormant death certificates** indefinitely and spread them again if an old copy resurfaces.

## 4.5 Summary · pp. 245–246

The abstraction changes what I have to think about. With RPC, I reason about a call, its result and what the caller waits for. With a queue, I reason about who keeps the message and when someone can process it. With multicast, I reason about which nodes forward it, how much duplicate work they do and which receivers they can reach.

### Check that it clicks

1. A server accepts an `append` request and then crashes before replying with a result. What did the acceptance acknowledgment establish? How would the situation differ if a durable queue confirmed that it stored the request?
2. Almost all nodes already have a new value. Why can pull-based gossip reach the last few efficiently? If the update was a deletion, what would happen if those nodes eventually sent an old copy to a node that simply erased its data?

## From the chapter to the federated learning project

The chapter's `append` example follows a local-looking call across a network and back. The project uses that same idea to coordinate training across processes. First work out what needs to move between them, then choose the shape of the calls.

### What gets sent in a training round?

**Federated learning** lets participants train a shared model while keeping their training data at each participant. Think of two workers that each have their own dataset. The **coordinator** sends them the same starting model parameter. Each worker trains locally and sends back its updated parameter. The coordinator **aggregates** the contributions, meaning it combines them into one shared value. With the Mean strategy, two contributions of 2 and 4 produce a new value of 3. That value becomes the starting point of the next round. The prototype uses a single number so the round is easy to follow.

**Flower** is a federated learning framework and a reference for understanding this training loop. In this repository, the Python coordinator and the Java and Python workers implement the loop themselves. Flower explains what the rounds are doing. gRPC carries the tasks and results between the processes. [Flower's federated learning tutorial](https://flower.ai/docs/framework/tutorial-series-what-is-federated-learning.html) and [Project architecture](../architecture/distributed.md)

### How gRPC puts the chapter's RPC pieces together

**gRPC** is a framework for defining and calling remote services. The project's `.proto` file plays the role of the chapter's **IDL**. It declares methods such as `SubmitTrainingResult` and describes the fields in each request and response. **Protocol Buffers**, or **Protobuf**, defines the message format and encodes those fields as bytes. Generated Java and Python client stubs let workers make the calls, and generated Python server bindings let the coordinator handle them. This is the chapter's marshaling example with a shared contract that both languages can use. [Project contract](../../contracts/federated_learning.proto) and [Introduction to gRPC](https://grpc.io/docs/what-is-grpc/introduction/)

Underneath, **HTTP/2** lets several calls share one connection. This is **multiplexing**. A worker can keep its task stream open while sending a separate result call. The number of messages in each direction determines the shape of an RPC. [gRPC core concepts](https://grpc.io/docs/what-is-grpc/core-concepts/)

| Call shape | What crosses the network |
| --- | --- |
| Unary | The client sends one request and the server sends one response. |
| Server streaming | The client sends one request and the server can send multiple responses. |
| Client streaming | The client can send multiple messages and the server sends one response. |
| Bidirectional streaming | Both sides can send multiple messages on the same call. |

### Why tasks and results use different calls

Each worker opens `ConnectParticipant` once and reconnects if needed. The Python coordinator sends training tasks down that call's **server stream** as rounds become ready. Wait, how does the server push a task if the worker is the client? The worker starts the call. The coordinator chooses when to send a message on the open response stream. This gives the worker new assignments without periodic requests for work.

When training finishes, the worker makes a separate **unary** `SubmitTrainingResult` call. It sends its contribution and gets an acknowledgment. The acknowledgment applies to that contribution. The round completes only after the coordinator gets a valid result from every selected worker. Similarly, the management client's `StartTraining` reply means the job started. It can call `GetTrainingStatus` to see whether the job has finished. That's the chapter's distinction between acceptance and completion in a real protocol. [Project protocol design](../docs/protocol/federated-learning.md)

A **deadline** limits how long the caller is willing to wait. If it expires during result submission, the coordinator may already have recorded the contribution. The project recognizes an identical retry for the same job, round, and participant and acknowledges it without counting it twice. Other gRPC facilities include TLS for protecting the connection, health checks for reporting service availability, and interceptors that run shared logic around calls. The rules for accepting results and finishing rounds belong to the application. [gRPC guides](https://grpc.io/docs/guides/) and [Project protocol design](../docs/protocol/federated-learning.md)

### Check that it clicks

A worker receives a task, trains, and submits its result. Which call did it open to receive the task? What would the acknowledgment tell it, and what would it still need to check to know whether the round had finished?

### Further reading

- [Flower framework documentation](https://flower.ai/docs/framework/) and [gRPC documentation](https://grpc.io/).
- Videos. [Video 1](https://www.youtube.com/watch?v=hVrwuMnCtok), [Video 2](https://www.youtube.com/watch?v=UQ-nXHwdSFU), [Video 3](https://www.youtube.com/watch?v=pBASqUbZgkY), [Video 4](https://www.youtube.com/watch?v=gnchfOojMk4).

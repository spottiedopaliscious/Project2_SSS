"""gRPC server for the distributed federated learning demo."""

import argparse
import asyncio
from functools import wraps
import os

import grpc

import federated_learning_pb2 as messages
from federated_learning_pb2_grpc import CoordinatorServiceServicer, add_CoordinatorServiceServicer_to_server
from state import CoordinatorState, Rejected


def unary(handler):
    @wraps(handler)
    async def call(self, request, context):
        try:
            return handler(self, request)
        except Rejected as error:
            await context.abort(error.code, error.details)
    return call


class CoordinatorService(CoordinatorServiceServicer):
    def __init__(self):
        # AsyncIO runs these state changes on one event loop. Only the stream waits for work.
        self.state = CoordinatorState()
        self.streams: dict[str, asyncio.Queue[messages.TrainingTask | None]] = {}

    @unary
    def RegisterParticipant(self, request):
        participant_id = request.participant_id
        self.state.register(participant_id)
        print(f"Registered participant {participant_id}", flush=True)
        return messages.ParticipantInfo(participant_id=participant_id)

    @unary
    def ListParticipants(self, request):
        return messages.ListParticipantsResponse(participants=[
            messages.ParticipantInfo(participant_id=participant_id, connected=participant_id in self.streams)
            for participant_id in self.state.participant_ids()
        ])

    @unary
    def CreateJob(self, request):
        if not request.HasField("config"):
            raise Rejected(grpc.StatusCode.INVALID_ARGUMENT, "Training configuration is required.")
        created = self.state.create(request.config).status()
        strategy = messages.AggregationStrategy.Name(created.config.aggregation_strategy)
        print(f"Created {created.job_id} with {created.config.num_rounds} round(s) and {strategy}", flush=True)
        return created

    @unary
    def StartTraining(self, request):
        job = self.state.job(request.job_id)
        self.enqueue(job.start(self.state.participant_ids()))
        started = job.status()
        print(f"Started {started.job_id} for {list(started.selected_participant_ids)}", flush=True)
        return started

    @unary
    def GetTrainingStatus(self, request):
        return self.state.job(request.job_id).status()

    async def ConnectParticipant(self, request, context):
        participant_id = request.participant_id
        try:
            self.state.require_participant(participant_id)
        except Rejected as error:
            await context.abort(error.code, error.details)

        stream = asyncio.Queue()
        previous = self.streams.get(participant_id)
        self.streams[participant_id] = stream
        if previous is not None:
            previous.put_nowait(None)
        for task in self.state.pending_tasks(participant_id):
            stream.put_nowait(task)

        print(f"Task stream open for {participant_id}", flush=True)
        try:
            while True:
                task = await stream.get()
                if self.streams.get(participant_id) is not stream:
                    await context.abort(grpc.StatusCode.ABORTED, "Task stream replaced by a newer connection.")
                print(f"Pushed {task.job_id} round {task.round_number} to {participant_id}", flush=True)
                yield task
        finally:
            if self.streams.get(participant_id) is stream:
                del self.streams[participant_id]
                print(f"Task stream closed for {participant_id}", flush=True)

    @unary
    def SubmitTrainingResult(self, request):
        submission = self.state.submit(request)
        self.enqueue(submission.next_tasks)
        if submission.outcome == messages.SUBMISSION_OUTCOME_ACCEPTED:
            print(f"Accepted {request.job_id} round {request.round_number} from "
                  f"{request.participant_id}: {request.local_parameter:g}", flush=True)
            status = submission.status
            if status.current_round > request.round_number or status.state == messages.JOB_STATE_COMPLETED:
                state = messages.JobState.Name(status.state)
                print(f"Aggregated {request.job_id} round {request.round_number}: "
                      f"{status.global_parameter:g} ({state})", flush=True)
        return messages.SubmitTrainingResultResponse(outcome=submission.outcome)

    def enqueue(self, tasks: list[messages.TrainingTask]) -> None:
        for task in tasks:
            stream = self.streams.get(task.participant_id)
            if stream is not None:
                stream.put_nowait(task)


async def serve(host: str, port: int) -> None:
    server = grpc.aio.server()
    add_CoordinatorServiceServicer_to_server(CoordinatorService(), server)
    bind_host = f"[{host}]" if ":" in host and not host.startswith("[") else host
    bound_port = server.add_insecure_port(f"{bind_host}:{port}")
    await server.start()
    print(f"Coordinator listening on {bind_host}:{bound_port} (PID {os.getpid()})", flush=True)
    try:
        await server.wait_for_termination()
    finally:
        await server.stop(0)


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("port", type=int, nargs="?", default=50051)
    args = parser.parse_args()
    if not 0 <= args.port <= 65535:
        parser.error("port must be between 0 and 65535")
    try:
        asyncio.run(serve(os.environ.get("FL_BIND_ADDRESS", "127.0.0.1"), args.port))
    except KeyboardInterrupt:
        pass


if __name__ == "__main__":
    main()
